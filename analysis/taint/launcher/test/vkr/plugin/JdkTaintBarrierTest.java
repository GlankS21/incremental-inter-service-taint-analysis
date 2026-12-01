package vkr.plugin;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which JDK classes {@link JdkTaintBarrier} keeps taint out of. */
class JdkTaintBarrierTest {

    @Test
    void coversCollectionsNumbersAndTextFormats() {
        assertTrue(JdkTaintBarrier.behindBarrier("java.util.HashMap"));
        assertTrue(JdkTaintBarrier.behindBarrier("java.util.stream.Collectors"));
        assertTrue(JdkTaintBarrier.behindBarrier("java.math.BigDecimal"));
        // the buffer wrappers of the formatters are shared by every caller under 1-call
        assertTrue(JdkTaintBarrier.behindBarrier("java.text.StringBufFactory$StringBufferImpl"));
        assertTrue(JdkTaintBarrier.behindBarrier("java.text.SimpleDateFormat"));
        assertTrue(JdkTaintBarrier.behindBarrier("java.text.MessageFormat"));
    }

    @Test
    void leavesOtherClassesAlone() {
        // strings and builders: JdkBuilderBarrier, with its own transfers
        assertFalse(JdkTaintBarrier.behindBarrier("java.lang.String"));
        assertFalse(JdkTaintBarrier.behindBarrier("java.lang.StringBuilder"));
        assertFalse(JdkTaintBarrier.behindBarrier("java.time.format.DateTimeFormatter"));
        assertFalse(JdkTaintBarrier.behindBarrier("org.springframework.web.context.request.ServletWebRequest"));
        assertFalse(JdkTaintBarrier.behindBarrier("shop.java.text.Formatter"));
    }
}
