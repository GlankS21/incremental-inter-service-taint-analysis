package vkr.plugin;

import pascal.taie.analysis.pta.core.cs.element.CSManager;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.ir.exp.Var;
import pascal.taie.language.classes.JMethod;

import java.util.Set;

/**
 * Keeps taint objects out of the bodies of the JDK string builders and of
 * {@code String.valueOf(Object)}: out of {@code this}, every parameter and every returned variable
 * of their methods. Taint follows the YAML transfers at each call site instead, in the caller's
 * context: {@code append} from the argument to the builder and from the builder to its result,
 * {@code toString} from the builder to the string.
 *
 * <p>javac before 9 compiles {@code "id: " + id} to
 * {@code new StringBuilder().append("id: ").append(id).toString()}, and the JDK bodies of these
 * calls ran next to the transfers. {@code StringBuilder.append(Object)} calls
 * {@code append(String.valueOf(obj))} at one call site, so under 1-call the builders of every caller
 * met in that callee's {@code this} and came back from its {@code return this} to every caller; and
 * {@code String.valueOf}'s {@code obj.toString()} returned the text of every object any caller
 * passed. Observed in train-ticket's ts-user-service (Java 7 bytecode): the password and user name
 * of {@code POST /users/register} reached the log lines of {@code deleteUser},
 * {@code deleteUserAuth}, {@code updateUser} and {@code JWTUtil.validateToken}, whose own values (a
 * UUID, an exception) held no taint; only the result of the JDK {@code append} did. Bytecode of
 * Java 9+ concatenates with {@code invokedynamic} ({@link StringConcatTaint}) and is not affected.
 *
 * <p>Lost by this barrier: an object that is not itself a taint object but holds taint in its
 * fields, appended or passed to {@code String.valueOf} without an explicit {@code toString()} call.
 * Its text came only through that shared {@code toString}. An explicit {@code toString()} call in
 * application code still carries it.
 */
public class JdkBuilderBarrier implements Plugin {

    static final Set<String> BUILDERS = Set.of("java.lang.AbstractStringBuilder", "java.lang.StringBuilder",
            "java.lang.StringBuffer");

    static final String VALUE_OF = "<java.lang.String: java.lang.String valueOf(java.lang.Object)>";

    private Solver solver;

    @Override
    public void setSolver(Solver solver) {
        this.solver = solver;
    }

    /** whether taint is kept out of the method of this class and signature */
    static boolean behindBarrier(String declaringClass, String signature) {
        return BUILDERS.contains(declaringClass) || VALUE_OF.equals(signature);
    }

    @Override
    public void onNewCSMethod(CSMethod csMethod) {
        JMethod method = csMethod.getMethod();
        if (method.isAbstract() || method.isNative()
                || !behindBarrier(method.getDeclaringClass().getName(), method.getSignature())) {
            return;
        }
        ContainerTaint.keepTaintOut(solver, csMethod);
        CSManager csManager = solver.getCSManager();
        for (Var ret : method.getIR().getReturnVars()) {
            solver.addPointerFilter(csManager.getCSVar(csMethod.getContext(), ret), ContainerTaint.NOT_TAINT);
        }
    }
}
