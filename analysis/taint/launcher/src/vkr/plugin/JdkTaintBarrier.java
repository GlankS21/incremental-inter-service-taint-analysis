package vkr.plugin;

import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.language.classes.JMethod;

import java.util.List;

/**
 * Keeps taint objects out of the JDK collection, stream, number and text-format code
 * ({@code java.util.*}, {@code java.math.*}, {@code java.text.*}).
 *
 * <p>Collection internals (HashMap.table and its nodes, ArrayList.elementData, stream sinks, the
 * maps built by Collectors) are allocated inside the JDK without heap context, so under 1-call every
 * collection of the service shares them: an element added anywhere comes out of every iterator
 * (observed: HashSet.iterator().next() in OrderServiceImpl.singleCurrency held 248 taints from
 * unrelated requests). Taint therefore never enters these methods, neither through their parameters
 * nor through the calls they make (callbacks, the methods of a library's map they are given): no
 * variable of their bodies holds a taint object or a carrier ({@link ContainerTaint#keepTaintOutOfBody}).
 * At the application call site taint follows the YAML transfers (iterator, next, get, stream, map,
 * collect, ...) and {@link ContainerTaint}, both in the caller's context. Real objects are not
 * filtered.
 *
 * <p>java.text: since JDK 21 every {@code Format} wraps the buffer it is given in a
 * {@code StringBufFactory$StringBufferImpl} (or {@code $StringBuilderImpl}) and returns the wrapper's
 * {@code asStringBuffer()}. The wrapper is allocated inside {@code StringBufFactory.of}, so under
 * 1-call the service has one of each, and their {@code sb} field holds every buffer any formatter was
 * given. {@code DateFormat.format(Date)} returned all of them: in mall-swarm's mall-admin,
 * {@code sdf.format(new Date())} in MinioController.upload held seven taints (six header reads inside
 * Servlet and Spring code, e.g. ServletWebRequest.validateIfMatch, and the parameter of
 * {@code POST /minio/delete}) and passed them to the log call of the upload's catch block. The text a formatter embeds is passed at the call site instead
 * ({@code MessageFormat.format}: {@link FormatArgsTaint}, {@code Normalizer.normalize}: a YAML transfer); lost: other java.text calls
 * on attacker text (a {@code MessageFormat} instance, {@code ChoiceFormat}).
 */
public class JdkTaintBarrier implements Plugin {

    /** java.math: BigDecimal arithmetic returns `this` or shared constants through internal helpers */
    private static final List<String> BEHIND_BARRIER = List.of("java.util.", "java.math.", "java.text.");

    private Solver solver;

    @Override
    public void setSolver(Solver solver) {
        this.solver = solver;
    }

    /** whether taint is kept out of the methods of this class */
    static boolean behindBarrier(String declaringClass) {
        return BEHIND_BARRIER.stream().anyMatch(declaringClass::startsWith);
    }

    @Override
    public void onNewCSMethod(CSMethod csMethod) {
        JMethod method = csMethod.getMethod();
        if (!behindBarrier(method.getDeclaringClass().getName())
                || method.isAbstract() || method.isNative()) {
            return;
        }
        ContainerTaint.keepTaintOutOfBody(solver, csMethod);
    }
}
