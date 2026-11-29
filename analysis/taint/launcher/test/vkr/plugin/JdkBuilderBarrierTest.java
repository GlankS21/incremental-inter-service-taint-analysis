package vkr.plugin;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which JDK methods {@link JdkBuilderBarrier} keeps taint out of. */
class JdkBuilderBarrierTest {

    @Test
    void coversEveryMethodOfTheBuilders() {
        assertTrue(JdkBuilderBarrier.behindBarrier("java.lang.StringBuilder",
                "<java.lang.StringBuilder: java.lang.StringBuilder append(java.lang.Object)>"));
        assertTrue(JdkBuilderBarrier.behindBarrier("java.lang.AbstractStringBuilder",
                "<java.lang.AbstractStringBuilder: java.lang.AbstractStringBuilder append(java.lang.String)>"));
        assertTrue(JdkBuilderBarrier.behindBarrier("java.lang.StringBuffer",
                "<java.lang.StringBuffer: java.lang.String toString()>"));
        assertTrue(JdkBuilderBarrier.behindBarrier("java.lang.StringBuilder",
                "<java.lang.StringBuilder: void <init>(java.lang.String)>"));
    }

    @Test
    void coversValueOfObjectOnly() {
        assertTrue(JdkBuilderBarrier.behindBarrier("java.lang.String",
                "<java.lang.String: java.lang.String valueOf(java.lang.Object)>"));
        // the other String methods keep their bodies (and the sanitizers of mk_db_config.py)
        assertFalse(JdkBuilderBarrier.behindBarrier("java.lang.String",
                "<java.lang.String: java.lang.String valueOf(char[])>"));
        assertFalse(JdkBuilderBarrier.behindBarrier("java.lang.String",
                "<java.lang.String: java.lang.String trim()>"));
        assertFalse(JdkBuilderBarrier.behindBarrier("java.lang.String",
                "<java.lang.String: java.lang.String toString()>"));
    }

    @Test
    void leavesOtherClassesAlone() {
        assertFalse(JdkBuilderBarrier.behindBarrier("java.lang.StringLatin1",
                "<java.lang.StringLatin1: java.lang.String newString(byte[],int,int)>"));
        assertFalse(JdkBuilderBarrier.behindBarrier("shop.order.StringBuilder",
                "<shop.order.StringBuilder: shop.order.StringBuilder append(java.lang.Object)>"));
        assertFalse(JdkBuilderBarrier.behindBarrier("user.dto.UserDto",
                "<user.dto.UserDto: java.lang.String toString()>"));
    }
}
