package ru.itmo.vkr.channels;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.NodeList;
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.Parameter;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.Expression;
import com.github.javaparser.ast.expr.MethodCallExpr;
import com.github.javaparser.ast.expr.NameExpr;
import com.github.javaparser.ast.expr.ObjectCreationExpr;
import ru.itmo.vkr.channels.model.CodeRef;
import ru.itmo.vkr.channels.model.DeadLetter;
import ru.itmo.vkr.channels.model.Listener;
import ru.itmo.vkr.channels.model.Publisher;
import ru.itmo.vkr.channels.model.QueueBinding;
import ru.itmo.vkr.channels.model.Unresolved;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Spring AMQP publishers, queue bindings and listeners of one service.
 * <p>
 * Besides direct {@code RabbitTemplate} sends, events written to a transactional outbox are
 * modelled as publishers at the place they are enqueued: the relay job that later forwards them
 * sends values read back from the database, which cannot be resolved statically.
 */
final class AmqpExtractor {

    /**
     * fanoutExchanges: the exchanges the module declares as fanout, which route a message to every
     * bound queue whatever the routing and binding keys
     */
    record Result(List<Publisher> publishers, List<QueueBinding> bindings, List<DeadLetter> deadLetters,
                  List<Listener> listeners, List<Unresolved> unresolved, Set<String> fanoutExchanges) {
    }

    /**
     * The bindings to a fanout exchange with the binding key {@code #}, which matches every routing key
     * as such an exchange does ({@code new Binding(q, QUEUE, exchange, "", null)} would otherwise match
     * only the empty routing key).
     */
    static List<QueueBinding> fanoutAsWildcard(List<QueueBinding> bindings, Set<String> fanoutExchanges) {
        return bindings.stream()
                .map(b -> fanoutExchanges.contains(b.exchange()) && !b.routingKey().equals("#")
                        ? new QueueBinding(b.service(), b.queue(), b.exchange(), "#", b.site()) : b)
                .distinct()
                .toList();
    }

    /**
     * A method that publishes an event through an outbox, and the positions of its arguments.
     */
    record OutboxSignature(String receiverTypeSuffix, String method, int exchangeArg, int routingKeyArg,
                           int payloadArg) {
    }

    static final List<OutboxSignature> DEFAULT_OUTBOX_SIGNATURES = List.of(
            new OutboxSignature("OutboxService", "enqueue", 0, 1, 2));

    private static final Set<String> TEMPLATE_TYPES = Set.of(
            "RabbitTemplate", "AmqpTemplate", "RabbitOperations", "RabbitMessagingTemplate");
    private static final Set<String> TEMPLATE_METHODS = Set.of(
            "convertAndSend", "send", "convertSendAndReceive", "convertSendAndReceiveAsType");
    private static final Set<String> NON_PAYLOAD_TYPES = Set.of("Message", "Channel", "MessageHeaders");
    static final String DLX_ARGUMENT = "x-dead-letter-exchange";
    static final String DLK_ARGUMENT = "x-dead-letter-routing-key";
    /** Exchange name of the AMQP default exchange, which routes by queue name. */
    static final String DEFAULT_EXCHANGE = "";

    private final Path root;
    private final ValueResolver resolver;
    private final List<OutboxSignature> outboxSignatures;

    AmqpExtractor(Path root, ValueResolver resolver, List<OutboxSignature> outboxSignatures) {
        this.root = root;
        this.resolver = resolver;
        this.outboxSignatures = outboxSignatures;
    }

    Result extract(SourceIndex.Module module) {
        Set<Publisher> publishers = new LinkedHashSet<>();
        Set<QueueBinding> bindings = new LinkedHashSet<>();
        Set<DeadLetter> deadLetters = new LinkedHashSet<>();
        List<Listener> listeners = new ArrayList<>();
        Set<Unresolved> unresolved = new LinkedHashSet<>();
        Set<String> fanout = new LinkedHashSet<>();
        for (CompilationUnit unit : module.units()) {
            for (MethodCallExpr call : unit.findAll(MethodCallExpr.class)) {
                // ExchangeBuilder.fanoutExchange(name)
                if (call.getNameAsString().equals("fanoutExchange") && call.getArguments().size() == 1
                        && call.getScope().map(s -> Ast.simpleName(s.toString()).equals("ExchangeBuilder")).orElse(false)) {
                    fanout.addAll(resolver.strings(call.getArgument(0), ValueResolver.Ctx.root(Ast.enclosingCallable(call))));
                }
                publisher(module, call, publishers, unresolved);
                builderBinding(module, call, bindings, unresolved);
                builderDeadLetter(module, call, deadLetters, unresolved);
            }
            for (ObjectCreationExpr creation : unit.findAll(ObjectCreationExpr.class)) {
                if (creation.getType().getNameAsString().equals("FanoutExchange") && creation.getArguments().isNonEmpty()) {
                    fanout.addAll(resolver.strings(creation.getArgument(0),
                            ValueResolver.Ctx.root(Ast.enclosingCallable(creation))));
                }
                if (creation.getType().getNameAsString().equals("Binding") && creation.getArguments().size() >= 4) {
                    addBindings(module, creation, creation.getArgument(0), creation.getArgument(2),
                            creation.getArgument(3), bindings, unresolved);
                }
                if (creation.getType().getNameAsString().equals("Queue") && creation.getArguments().size() == 5) {
                    // new Queue(name, durable, exclusive, autoDelete, arguments)
                    Map<String, Expression> arguments = queueArguments(creation.getArgument(4));
                    addDeadLetters(module, creation, creation.getArgument(0), arguments.get(DLX_ARGUMENT),
                            arguments.get(DLK_ARGUMENT), deadLetters, unresolved);
                }
            }
            listeners(module, unit, listeners, bindings, unresolved, fanout);
        }
        return new Result(List.copyOf(publishers), List.copyOf(bindings), List.copyOf(deadLetters), listeners,
                List.copyOf(unresolved), Set.copyOf(fanout));
    }

    // ------------------------------------------------------------------ publishers

    private void publisher(SourceIndex.Module module, MethodCallExpr call, Set<Publisher> out,
                           Set<Unresolved> unresolved) {
        String receiver = resolver.receiverType(call).orElse(null);
        if (receiver == null) {
            return;
        }
        String name = call.getNameAsString();
        NodeList<Expression> args = call.getArguments();
        Expression exchange;
        Expression routingKey;
        Expression payload;
        String mechanism;
        if (TEMPLATE_TYPES.contains(receiver) && TEMPLATE_METHODS.contains(name)) {
            mechanism = "RABBIT_TEMPLATE";
            // convertAndSend(exchange, routingKey, message, ...) vs convertAndSend(routingKey, message, postProcessor)
            // and convertAndSend(routingKey, message, correlationData)
            boolean explicitExchange = args.size() >= 3
                    && !(args.get(2).isLambdaExpr() || args.get(2).isMethodReferenceExpr())
                    && !(args.size() == 3 && resolver.typeOf(args.get(2), ValueResolver.Ctx.root(Ast.enclosingCallable(call)))
                            .filter("CorrelationData"::equals).isPresent());
            if (explicitExchange) {
                exchange = args.get(0);
                routingKey = args.get(1);
                payload = args.get(2);
            } else if (args.size() >= 2) {
                exchange = null;
                routingKey = args.get(0);
                payload = args.get(1);
            } else {
                return;
            }
        } else {
            Optional<OutboxSignature> signature = outboxSignatures.stream()
                    .filter(s -> receiver.endsWith(s.receiverTypeSuffix()) && s.method().equals(name))
                    .filter(s -> args.size() > Math.max(s.payloadArg(), Math.max(s.exchangeArg(), s.routingKeyArg())))
                    .findFirst();
            if (signature.isEmpty()) {
                return;
            }
            mechanism = "OUTBOX";
            exchange = args.get(signature.get().exchangeArg());
            routingKey = args.get(signature.get().routingKeyArg());
            payload = args.get(signature.get().payloadArg());
        }

        CodeRef sendSite = Ast.ref(call, root);
        for (ValueResolver.Ctx ctx : resolver.contextsFor(call)) {
            MethodCallExpr originCall = ctx.originSite();
            CodeRef origin = originCall == null ? sendSite : Ast.ref(originCall, root);
            Set<String> exchanges = exchange == null ? Set.of(DEFAULT_EXCHANGE) : resolver.strings(exchange, ctx);
            Set<String> keys = resolver.strings(routingKey, ctx);
            if (exchanges.isEmpty() || keys.isEmpty()) {
                boolean relay = Ast.enclosingType(call).getNameAsString().contains("Outbox");
                unresolved.add(new Unresolved(module.name(), relay ? "PUBLISHER_RELAY" : "PUBLISHER",
                        (relay ? "outbox relay, its events are modelled where they are enqueued: " : "")
                                + "exchange/routing key not statically known in " + call, origin));
                continue;
            }
            String payloadType = resolver.typeOf(payload, ctx).orElse(null);
            for (String ex : exchanges) {
                for (String key : keys) {
                    String id = "pub:" + module.name() + ":" + origin.label() + ":" + ex + "/" + key;
                    out.add(new Publisher(id, module.name(), mechanism, ex, key, payloadType, origin, sendSite));
                }
            }
        }
    }

    // ------------------------------------------------------------------ bindings

    /**
     * {@code BindingBuilder.bind(queue).to(exchange).with(key)}; a binding without {@code with}
     * (fanout exchange) receives every routing key.
     */
    private void builderBinding(SourceIndex.Module module, MethodCallExpr to, Set<QueueBinding> out,
                                Set<Unresolved> unresolved) {
        if (!to.getNameAsString().equals("to") || to.getArguments().size() != 1) {
            return;
        }
        Optional<MethodCallExpr> bind = to.getScope()
                .filter(Expression::isMethodCallExpr)
                .map(Expression::asMethodCallExpr)
                .filter(call -> call.getNameAsString().equals("bind") && call.getArguments().size() == 1)
                .filter(call -> call.getScope().map(s -> Ast.simpleName(s.toString()).equals("BindingBuilder")).orElse(false));
        if (bind.isEmpty()) {
            return;
        }
        Expression key = to.getParentNode()
                .filter(MethodCallExpr.class::isInstance)
                .map(MethodCallExpr.class::cast)
                .filter(with -> with.getNameAsString().equals("with") && with.getArguments().isNonEmpty())
                .filter(with -> with.getScope().filter(scope -> scope == to).isPresent())
                .map(with -> with.getArgument(0))
                .orElse(null);
        addBindings(module, to, bind.get().getArgument(0), to.getArgument(0), key, out, unresolved);
    }

    private void addBindings(SourceIndex.Module module, Node site, Expression queue, Expression exchange,
                             Expression key, Set<QueueBinding> out, Set<Unresolved> unresolved) {
        for (ValueResolver.Ctx ctx : resolver.contextsFor(site)) {
            MethodCallExpr originCall = ctx.originSite();
            CodeRef ref = Ast.ref(originCall == null ? site : originCall, root);
            Set<String> queues = resolver.strings(queue, ctx);
            Set<String> exchanges = resolver.strings(exchange, ctx);
            Set<String> keys = key == null ? Set.of("#") : resolver.strings(key, ctx);
            if (queues.isEmpty() || exchanges.isEmpty() || keys.isEmpty()) {
                unresolved.add(new Unresolved(module.name(), "BINDING",
                        "queue, exchange or binding key not statically known in " + site, ref));
                continue;
            }
            for (String q : queues) {
                for (String ex : exchanges) {
                    for (String k : keys) {
                        out.add(new QueueBinding(module.name(), q, ex, k, ref));
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ dead letters

    /**
     * {@code QueueBuilder.durable(name).deadLetterExchange(x).deadLetterRoutingKey(k).build()}, also
     * with {@code withArgument("x-dead-letter-exchange", x)} or {@code withArguments(map)}. Only
     * the outermost call of the chain is inspected.
     */
    private void builderDeadLetter(SourceIndex.Module module, MethodCallExpr outer, Set<DeadLetter> out,
                                   Set<Unresolved> unresolved) {
        boolean outermost = outer.getParentNode()
                .filter(parent -> parent instanceof MethodCallExpr call
                        && call.getScope().filter(scope -> scope == outer).isPresent())
                .isEmpty();
        if (!outermost) {
            return;
        }
        Map<String, Expression> arguments = new LinkedHashMap<>();
        Expression chain = outer;
        MethodCallExpr factory = null;
        while (chain instanceof MethodCallExpr call) {
            NodeList<Expression> args = call.getArguments();
            switch (call.getNameAsString()) {
                case "deadLetterExchange" -> {
                    if (args.size() == 1) {
                        arguments.putIfAbsent(DLX_ARGUMENT, args.get(0));
                    }
                }
                case "deadLetterRoutingKey" -> {
                    if (args.size() == 1) {
                        arguments.putIfAbsent(DLK_ARGUMENT, args.get(0));
                    }
                }
                case "withArgument" -> {
                    if (args.size() == 2) {
                        resolver.strings(args.get(0), ValueResolver.Ctx.root(null))
                                .forEach(key -> arguments.putIfAbsent(key, args.get(1)));
                    }
                }
                case "withArguments" -> {
                    if (args.size() == 1) {
                        queueArguments(args.get(0)).forEach(arguments::putIfAbsent);
                    }
                }
                default -> {
                }
            }
            if (call.getScope().filter(s -> Ast.simpleName(s.toString()).equals("QueueBuilder")).isPresent()) {
                factory = call;
            }
            chain = call.getScope().orElse(null);
        }
        if (factory == null || factory.getArguments().isEmpty()) {
            return;
        }
        addDeadLetters(module, outer, factory.getArgument(0), arguments.get(DLX_ARGUMENT), arguments.get(DLK_ARGUMENT),
                out, unresolved);
    }

    /**
     * Entries of a queue-arguments map: a local {@code Map} filled with {@code put} calls in the
     * same method, or {@code Map.of(k1, v1, ...)}.
     */
    private Map<String, Expression> queueArguments(Expression map) {
        Map<String, Expression> entries = new LinkedHashMap<>();
        if (map instanceof MethodCallExpr call && call.getNameAsString().equals("of")
                && call.getScope().filter(s -> s.toString().equals("Map")).isPresent()) {
            for (int i = 0; i + 1 < call.getArguments().size(); i += 2) {
                Expression value = call.getArgument(i + 1);
                resolver.strings(call.getArgument(i), ValueResolver.Ctx.root(null))
                        .forEach(key -> entries.putIfAbsent(key, value));
            }
        } else if (map instanceof NameExpr name && Ast.enclosingCallable(name) != null) {
            for (MethodCallExpr put : Ast.enclosingCallable(name).findAll(MethodCallExpr.class)) {
                if (put.getNameAsString().equals("put") && put.getArguments().size() == 2
                        && put.getScope().filter(s -> s instanceof NameExpr n
                                && n.getNameAsString().equals(name.getNameAsString())).isPresent()) {
                    resolver.strings(put.getArgument(0), ValueResolver.Ctx.root(null))
                            .forEach(key -> entries.putIfAbsent(key, put.getArgument(1)));
                }
            }
        }
        return entries;
    }

    private void addDeadLetters(SourceIndex.Module module, Node site, Expression queue, Expression exchange,
                                Expression key, Set<DeadLetter> out, Set<Unresolved> unresolved) {
        if (exchange == null) {
            return;
        }
        for (ValueResolver.Ctx ctx : resolver.contextsFor(site)) {
            MethodCallExpr originCall = ctx.originSite();
            CodeRef ref = Ast.ref(originCall == null ? site : originCall, root);
            Set<String> queues = resolver.strings(queue, ctx);
            Set<String> exchanges = resolver.strings(exchange, ctx);
            Set<String> keys = key == null ? null : resolver.strings(key, ctx);
            if (queues.isEmpty() || exchanges.isEmpty() || (keys != null && keys.isEmpty())) {
                unresolved.add(new Unresolved(module.name(), "DEAD_LETTER",
                        "queue, dead-letter exchange or dead-letter routing key not statically known in " + site,
                        ref));
                continue;
            }
            for (String q : queues) {
                for (String ex : exchanges) {
                    if (keys == null) {
                        out.add(new DeadLetter(module.name(), q, ex, null, ref));
                    } else {
                        keys.forEach(k -> out.add(new DeadLetter(module.name(), q, ex, k, ref)));
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ listeners

    private void listeners(SourceIndex.Module module, CompilationUnit unit, List<Listener> out,
                           Set<QueueBinding> bindings, Set<Unresolved> unresolved, Set<String> fanout) {
        for (ClassOrInterfaceDeclaration type : unit.findAll(ClassOrInterfaceDeclaration.class)) {
            Optional<AnnotationExpr> classListener = Ast.annotation(type, "RabbitListener");
            for (MethodDeclaration method : type.getMethods()) {
                Optional<AnnotationExpr> methodListener = Ast.annotation(method, "RabbitListener");
                if (methodListener.isPresent()) {
                    addListeners(module, methodListener.get(), method, "METHOD", out, bindings, unresolved, fanout);
                } else if (classListener.isPresent() && Ast.hasAnnotation(method, "RabbitHandler")) {
                    addListeners(module, classListener.get(), method, "TYPE", out, bindings, unresolved, fanout);
                }
            }
        }
    }

    private void addListeners(SourceIndex.Module module, AnnotationExpr listener, MethodDeclaration handler,
                              String dispatch, List<Listener> out, Set<QueueBinding> bindings,
                              Set<Unresolved> unresolved, Set<String> fanout) {
        CodeRef ref = Ast.ref(handler, root);
        Set<String> queues = new LinkedHashSet<>();
        for (Expression queue : Ast.attribute(listener, "queues", "queuesToDeclare")) {
            queues.addAll(names(queue));
        }
        // declarative topology: @RabbitListener(bindings = @QueueBinding(value = @Queue, exchange = @Exchange, key = ...))
        for (Expression declared : Ast.attribute(listener, "bindings")) {
            if (!(declared instanceof AnnotationExpr queueBinding)) {
                continue;
            }
            Set<String> boundQueues = names(Ast.attribute(queueBinding, "value"));
            Set<String> exchanges = names(Ast.attribute(queueBinding, "exchange"));
            // @Exchange(type = ExchangeTypes.FANOUT) or type = "fanout"
            for (Expression exchange : Ast.attribute(queueBinding, "exchange")) {
                if (exchange instanceof AnnotationExpr exchangeAnnotation && Ast.attribute(exchangeAnnotation, "type").stream()
                        .anyMatch(t -> t.toString().equals("\"fanout\"") || t.toString().endsWith("FANOUT"))) {
                    fanout.addAll(names(exchangeAnnotation));
                }
            }
            Set<String> keys = names(Ast.attribute(queueBinding, "key"));
            queues.addAll(boundQueues);
            for (String q : boundQueues) {
                for (String ex : exchanges) {
                    for (String k : keys.isEmpty() ? Set.of("#") : keys) {
                        bindings.add(new QueueBinding(module.name(), q, ex, k, ref));
                    }
                }
            }
        }
        queues.removeIf(q -> q.contains("${") || q.contains("#{"));
        if (queues.isEmpty()) {
            unresolved.add(new Unresolved(module.name(), "LISTENER",
                    "queue names not statically known in " + listener, ref));
            return;
        }
        Optional<Parameter> payload = payloadParameter(handler);
        for (String queue : queues) {
            out.add(new Listener("lis:" + module.name() + ":" + ref.label() + ":" + queue, module.name(), queue,
                    dispatch, payload.map(p -> Ast.typeName(p.getType())).orElse(null),
                    payload.map(Parameter::getNameAsString).orElse(null), ref));
        }
    }

    private Set<String> names(List<Expression> expressions) {
        Set<String> names = new LinkedHashSet<>();
        expressions.forEach(e -> names.addAll(names(e)));
        return names;
    }

    /**
     * Names given by a string expression or by a {@code @Queue}/{@code @Exchange} annotation.
     */
    private Set<String> names(Expression expression) {
        if (expression instanceof AnnotationExpr annotation) {
            return names(Ast.attribute(annotation, "value", "name"));
        }
        return resolver.strings(expression, ValueResolver.Ctx.root(null));
    }

    private static Optional<Parameter> payloadParameter(MethodDeclaration handler) {
        Optional<Parameter> annotated = handler.getParameters().stream()
                .filter(p -> Ast.hasAnnotation(p, "Payload"))
                .findFirst();
        if (annotated.isPresent()) {
            return annotated;
        }
        return handler.getParameters().stream()
                .filter(p -> !Ast.hasAnnotation(p, "Header") && !Ast.hasAnnotation(p, "Headers"))
                .filter(p -> !NON_PAYLOAD_TYPES.contains(Ast.typeName(p.getType())))
                .findFirst();
    }
}
