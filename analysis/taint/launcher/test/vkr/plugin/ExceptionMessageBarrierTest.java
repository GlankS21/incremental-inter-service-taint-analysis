package vkr.plugin;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which results of the methods of an exception type {@link ExceptionMessageBarrier} keeps taint out of. */
class ExceptionMessageBarrierTest {

    @Test
    void stringResultsAreMessages() {
        // getMessage, getLocalizedMessage, toString, getMessageSuffix, _buildMessage, ...
        assertTrue(ExceptionMessageBarrier.returnsMessage("java.lang.String"));
    }

    @Test
    void otherResultsAreLeftAlone() {
        // e.g. JsonMappingException.getPath(), BindException.getBindingResult(): not the message
        assertFalse(ExceptionMessageBarrier.returnsMessage("java.util.List"));
        assertFalse(ExceptionMessageBarrier.returnsMessage("java.lang.Object"));
        assertFalse(ExceptionMessageBarrier.returnsMessage("java.lang.StringBuilder"));
    }
}
