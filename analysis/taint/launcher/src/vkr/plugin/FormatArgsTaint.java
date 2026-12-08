package vkr.plugin;

import pascal.taie.analysis.graph.flowgraph.FlowKind;
import pascal.taie.analysis.pta.core.cs.context.Context;
import pascal.taie.analysis.pta.core.cs.element.CSManager;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.CSVar;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.core.solver.Transfer;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.analysis.pta.pts.PointsToSet;
import pascal.taie.ir.IR;
import pascal.taie.ir.exp.NewArray;
import pascal.taie.ir.exp.Var;
import pascal.taie.ir.proginfo.MethodRef;
import pascal.taie.ir.stmt.Invoke;
import pascal.taie.ir.stmt.New;
import pascal.taie.ir.stmt.Stmt;
import pascal.taie.ir.stmt.StoreArray;
import pascal.taie.language.classes.ClassHierarchy;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JMethod;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Taint of the arguments of a text formatter: {@code String.format(fmt, args...)},
 * {@code MessageFormat.format(fmt, args...)} and Spring's {@code MessageSource.getMessage(code, args,
 * locale)} return text that holds their arguments. {@link JdkTaintBarrier} keeps taint out of the
 * JDK bodies (and Spring's message sources hold no request data), so the taint is passed here, at the
 * application call site.
 *
 * <p>A YAML transfer from the array's elements ({@code 1[*]}) reads them from the array object, and
 * under 1-call an array has no heap context: the varargs array that javac builds in a helper
 * ({@code static String label(String v) { return String.format("id %s", v); }}) is one object for
 * every caller of the helper, so the call with a constant got the taint of the call with a request
 * parameter. When the array is built in the calling method and used for nothing else (javac's
 * varargs array, {@code new Object[]{a, b}}), its elements are the variables stored into it, read
 * here in the caller's context. Another array (a parameter: {@code log(String fmt, Object... args)})
 * is read through its objects, as the YAML transfer did. A taint object the array argument itself
 * points to (a tainted array) passes too.
 */
public class FormatArgsTaint implements Plugin {

    /** declaring class, method name and parameter types of a formatter -> index of its argument array */
    private record Formatter(String cls, String name, List<String> params, int args) {
    }

    private static final List<Formatter> FORMATTERS = List.of(
            new Formatter("java.lang.String", "format", List.of("java.lang.String", "java.lang.Object[]"), 1),
            new Formatter("java.text.MessageFormat", "format", List.of("java.lang.String", "java.lang.Object[]"), 1),
            new Formatter("org.springframework.context.MessageSource", "getMessage",
                    List.of("java.lang.String", "java.lang.Object[]", "java.util.Locale"), 1));

    /** passes taint objects only: the formatter's result is new text, not one of its arguments */
    private static final Transfer TAINT_ONLY = (edge, input) -> {
        PointsToSet out = input.copy();
        out.removeIf(o -> !ContainerTaint.isTaint(o));
        return out;
    };

    private Solver solver;

    private CSManager csManager;

    private ClassHierarchy hierarchy;

    /** array argument of a formatter that is read through its objects -> the results it goes to */
    private final Map<CSVar, List<CSVar>> sharedArrays = new HashMap<>();

    /** (array object, result) pairs already linked */
    private final Set<List<Object>> linked = new HashSet<>();

    @Override
    public void setSolver(Solver solver) {
        this.solver = solver;
        this.csManager = solver.getCSManager();
        this.hierarchy = solver.getHierarchy();
    }

    @Override
    public void onNewCSMethod(CSMethod csMethod) {
        JMethod method = csMethod.getMethod();
        if (method.isAbstract() || method.isNative() || !method.getDeclaringClass().isApplication()) {
            return;
        }
        Context ctx = csMethod.getContext();
        IR ir = method.getIR();
        ir.invokes(false).forEach(invoke -> register(ctx, ir, invoke)); // no invokedynamic
    }

    private void register(Context ctx, IR ir, Invoke invoke) {
        Var result = invoke.getResult();
        Integer index = argsIndex(invoke.getMethodRef());
        if (result == null || index == null || index >= invoke.getInvokeExp().getArgCount()) {
            return;
        }
        Var array = invoke.getInvokeExp().getArg(index);
        CSVar res = csManager.getCSVar(ctx, result);
        CSVar arr = csManager.getCSVar(ctx, array);
        List<Var> elements = localElements(ir, invoke, array);
        if (elements != null) {
            for (Var e : elements) {
                solver.addPFGEdge(csManager.getCSVar(ctx, e), res, FlowKind.OTHER, TAINT_ONLY);
            }
        } else {
            sharedArrays.computeIfAbsent(arr, k -> new ArrayList<>()).add(res);
        }
        // a tainted array (getParameterValues) passes in both cases
        solver.addPFGEdge(arr, res, FlowKind.OTHER, TAINT_ONLY);
        if (elements == null) {
            link(solver.getPointsToSetOf(arr), res);
        }
    }

    /** the index of the argument array when the call is to a formatter, else null */
    private Integer argsIndex(MethodRef ref) {
        List<String> params = ref.getParameterTypes().stream().map(t -> t.getName()).toList();
        JClass cls = ref.getDeclaringClass();
        for (Formatter f : FORMATTERS) {
            if (f.name().equals(ref.getName()) && f.params().equals(params) && isSub(f.cls(), cls)) {
                return f.args();
            }
        }
        return null;
    }

    private boolean isSub(String parent, JClass cls) {
        if (cls == null) {
            return false;
        }
        if (cls.getName().equals(parent)) {
            return true;
        }
        JClass p = hierarchy.getClass(parent);
        return p != null && hierarchy.isSubclass(p, cls);
    }

    /**
     * the variables stored into {@code array} when it is built in this method by one {@code new} and
     * used only by those stores and this call; else null
     */
    static List<Var> localElements(IR ir, Invoke call, Var array) {
        if (ir.getParams().contains(array) || array == ir.getThis()) {
            return null;
        }
        int news = 0;
        List<Var> elements = new ArrayList<>();
        for (Stmt s : ir) {
            if (s.getDef().filter(array::equals).isPresent()) {
                if (!(s instanceof New n && n.getRValue() instanceof NewArray)) {
                    return null;
                }
                news++;
            } else if (s instanceof StoreArray store && store.getArrayAccess().getBase().equals(array)) {
                elements.add(store.getRValue());
            } else if (s != call && s.getUses().stream().anyMatch(u -> u.equals(array)
                    || (u instanceof pascal.taie.ir.exp.ArrayAccess a && a.getBase().equals(array)))) {
                return null; // passed on, stored or read elsewhere: other code may fill it
            }
        }
        return news == 1 ? elements : null;
    }

    @Override
    public void onNewPointsToSet(CSVar csVar, PointsToSet pts) {
        for (CSVar res : sharedArrays.getOrDefault(csVar, List.of())) {
            link(pts, res);
        }
    }

    /** the elements of the array objects go to the result: the YAML transfer's {@code 1[*]} */
    private void link(PointsToSet arrays, CSVar res) {
        if (arrays == null) {
            return;
        }
        for (CSObj obj : arrays) {
            if (!ContainerTaint.isTaint(obj) && linked.add(List.of(obj, res))) {
                solver.addPFGEdge(csManager.getArrayIndex(obj), res, FlowKind.OTHER, TAINT_ONLY);
            }
        }
    }
}
