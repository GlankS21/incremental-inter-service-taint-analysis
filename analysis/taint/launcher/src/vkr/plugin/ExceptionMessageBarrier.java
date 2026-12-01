package vkr.plugin;

import pascal.taie.World;
import pascal.taie.analysis.pta.core.cs.element.CSMethod;
import pascal.taie.analysis.pta.core.cs.element.CSObj;
import pascal.taie.analysis.pta.core.cs.element.CSVar;
import pascal.taie.analysis.pta.core.solver.Solver;
import pascal.taie.analysis.pta.plugin.Plugin;
import pascal.taie.analysis.pta.pts.PointsToSet;
import pascal.taie.ir.exp.Var;
import pascal.taie.language.classes.JClass;
import pascal.taie.language.classes.JField;
import pascal.taie.language.classes.JMethod;
import pascal.taie.language.type.ClassType;
import pascal.taie.language.type.Type;
import pascal.taie.language.type.TypeSystem;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Taint is not tracked through exception objects: no field of a {@code Throwable} (detailMessage,
 * and the fields subclasses build their message from) holds taint, and no string an instance method
 * of a {@code Throwable} returns does ({@code getMessage}, {@code getLocalizedMessage},
 * {@code toString}, and the helpers subclasses build their message with).
 *
 * <p>Tai-e merges the exception objects of one type, and framework code builds messages in shared
 * helpers, so these fields became program-wide unions: in inventory with seeded SQL injection V08,
 * 54 exception types caught by OutboxPublisher.publishPending held the same six taints in
 * detailMessage, charsetName, input, typeName, ... (the SQL of a request thread, the outbox row's
 * event type and id), and every seeded injection was also reported as log injection there. Turning
 * the merging off made the run 3.5 times slower and left the messages tainted. Lost by this
 * barrier: a request's own input echoed in an exception message and logged (CWE-117 through
 * {@code ex.getMessage()}).
 *
 * <p>The strings: a subclass may build its message from objects its fields refer to, and those are
 * not exception objects, so their fields keep taint. Jackson's {@code JsonProcessingException}
 * appends {@code getMessageSuffix()} and its location, {@code JsonMappingException} its reference
 * path, Spring Data's {@code PropertyReferenceException} its property matches; these objects are
 * allocated inside the libraries and shared by every caller under 1-call. In mall-swarm's mall-admin,
 * {@code e.getMessage()} in the catch block of MinioController.upload returned seven taints that way
 * (six header reads inside Servlet and Spring code and the parameter of {@code POST /minio/delete})
 * and reached its log call.
 */
public class ExceptionMessageBarrier implements Plugin {

    private Solver solver;

    private TypeSystem types;

    private Type throwable;

    private final Map<Type, Boolean> exceptionTypes = new HashMap<>();

    private final Map<JClass, List<JField>> fields = new HashMap<>();

    private final Set<CSObj> filtered = new HashSet<>();

    @Override
    public void setSolver(Solver solver) {
        this.solver = solver;
        this.types = World.get().getTypeSystem();
        this.throwable = types.getType("java.lang.Throwable");
    }

    /** the strings the instance methods of an exception type return hold no taint */
    @Override
    public void onNewCSMethod(CSMethod csMethod) {
        JMethod method = csMethod.getMethod();
        if (method.isStatic() || method.isAbstract() || method.isNative()
                || !returnsMessage(method.getReturnType().getName())
                || !isException(method.getDeclaringClass().getType())) {
            return;
        }
        for (Var ret : method.getIR().getReturnVars()) {
            solver.addPointerFilter(solver.getCSManager().getCSVar(csMethod.getContext(), ret), ContainerTaint.NOT_TAINT);
        }
    }

    /** whether a method of an exception type returning this type returns (part of) its message */
    static boolean returnsMessage(String returnType) {
        return "java.lang.String".equals(returnType);
    }

    private boolean isException(Type type) {
        return exceptionTypes.computeIfAbsent(type, t -> types.isSubtype(throwable, t));
    }

    @Override
    public void onNewPointsToSet(CSVar csVar, PointsToSet pts) {
        for (CSObj obj : pts) {
            if (isException(obj.getObject().getType())
                    && !ContainerTaint.isTaint(obj) && filtered.add(obj)
                    && obj.getObject().getType() instanceof ClassType type) {
                for (JField field : fields.computeIfAbsent(type.getJClass(), ExceptionMessageBarrier::instanceFields)) {
                    solver.addPointerFilter(solver.getCSManager().getInstanceField(obj, field), ContainerTaint.NOT_TAINT);
                }
            }
        }
    }

    private static List<JField> instanceFields(JClass cls) {
        List<JField> out = new ArrayList<>();
        for (JClass c = cls; c != null; c = c.getSuperClass()) {
            c.getDeclaredFields().stream().filter(f -> !f.isStatic()).forEach(out::add);
        }
        return out;
    }
}
