package vkr.plugin;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which calls {@link ContainerTaint} treats as a copy of their last argument into the base. */
class ContainerTaintTest {

    @Test
    void bulkWritesAndCopyConstructorsCopy() {
        assertTrue(ContainerTaint.copies(false, "addAll"));   // list.addAll(c), list.addAll(i, c)
        assertTrue(ContainerTaint.copies(false, "<init>"));   // new ArrayList<>(c)
        assertTrue(ContainerTaint.copies(true, "putAll"));    // map.putAll(m)
        assertTrue(ContainerTaint.copies(true, "<init>"));    // new HashMap<>(m)
    }

    @Test
    void otherCallsDoNotCopy() {
        assertFalse(ContainerTaint.copies(false, "putAll"));
        assertFalse(ContainerTaint.copies(true, "addAll"));
        assertFalse(ContainerTaint.copies(false, "add"));
        assertFalse(ContainerTaint.copies(false, "retainAll"));
        assertFalse(ContainerTaint.copies(true, "put"));
    }
}
