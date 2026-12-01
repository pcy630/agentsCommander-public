package dev.agentsmaster.persistence;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

/**
 * The title rule of defect 2, as a pure function.
 *
 * <p>Every case below is one the sidebar would otherwise show wrong: a leading indent, an emoji at the
 * cut, a full-width space, a single character, a message longer than the limit.
 */
class ConversationTitleTest {

    @Test
    void keepsTheFirstTenCodePointsOfARealSentence() {
        assertEquals("帮我修复这个报错并补", ConversationTitle.of("帮我修复这个报错并补一个回归测试"));
    }

    @Test
    void foldsWhitespaceInsteadOfSpendingTheTitleOnIt() {
        assertEquals("请检查 lockfi", ConversationTitle.of("\n\n   请检查   lockfile\t里为什么有两条 react"));
    }

    @Test
    void treatsAFullWidthSpaceAsWhitespace() {
        assertEquals("部署到生产环境", ConversationTitle.of("\u3000　部署到生产环境"));
    }

    @Test
    void neverSplitsAnEmojiSurrogatePair() {
        String title = ConversationTitle.of("👨‍💻👨‍💻👨‍💻👨‍💻👨‍💻👨‍💻👨‍💻👨‍💻👨‍💻👨‍💻👨‍💻next");
        assertNotNull(title);
        assertEquals(10, title.codePointCount(0, title.length()));
        // A half surrogate would render as U+FFFD; the last code point must be a whole emoji component.
        assertFalse(title.contains("\uFFFD"), "the cut must not split a surrogate pair");
    }

    @Test
    void keepsASingleCharacter() {
        assertEquals("改", ConversationTitle.of("改"));
    }

    @Test
    void aBlankMessageHasNoTitle() {
        assertNull(ConversationTitle.of(""));
        assertNull(ConversationTitle.of("   \n\t\u3000 "));
        assertNull(ConversationTitle.of(null));
    }

    @Test
    void theLimitIsAParameterSoTheRuleStaysTestable() {
        assertEquals("一 二 三", ConversationTitle.of("一 二 三 四", 5));
        assertEquals("一二三", ConversationTitle.of("一二三四", 3));
        assertThrows(IllegalArgumentException.class, () -> ConversationTitle.of("x", 0));
    }
}
