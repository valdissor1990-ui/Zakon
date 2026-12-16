package ru.zakon.app

import org.junit.Assert.assertEquals
import org.junit.Test

class ArticleHeadingTest {
    @Test
    fun removesNumberAndHeadingWhenTitleMatches() {
        val body = "СТАТЬЯ 23. Осуществление общественного контроля\n1. Текст."
        assertEquals(
            "1. Текст.",
            stripArticleHeading(body, "23", "Осуществление общественного контроля")
        )
    }

    @Test
    fun removesOnlyArticleNumberWhenTitleDiffers() {
        assertEquals(
            "Другой заголовок\n1. Текст.",
            stripArticleHeading("Статья 20.1. Другой заголовок\n1. Текст.", "20.1", "Заголовок")
        )
    }

    @Test
    fun keepsBodyWithoutArticlePrefix() {
        val body = "1. Текст нормы."
        assertEquals(body, stripArticleHeading(body, "5", "Заголовок"))
    }

    @Test
    fun doesNotMatchLongerArticleNumber() {
        val body = "Статья 50. Чужая норма"
        assertEquals(body, stripArticleHeading(body, "5", "Чужая норма"))
    }

    @Test
    fun removesHeadingWrappedAcrossLines() {
        // Packs wrap long headings: the title has a space where the body has a newline.
        val body = "Статья 1280.1. Использование правомерно обнародованных произведения\n" +
            "литературы, изобразительных произведений\n1. Текст нормы."
        assertEquals(
            "1. Текст нормы.",
            stripArticleHeading(
                body,
                "1280.1",
                "Использование правомерно обнародованных произведения литературы, " +
                    "изобразительных произведений"
            )
        )
    }

    @Test
    fun doesNotCutTitleThatIsPrefixOfAnotherWord() {
        // The number prefix is still removed; the longer word must stay intact.
        assertEquals(
            "Трудовая деятельность\n1. Текст.",
            stripArticleHeading("Статья 9. Трудовая деятельность\n1. Текст.", "9", "Труд")
        )
    }

    @Test
    fun keepsHeadingWhenTitleIsBlank() {
        assertEquals(
            "Заголовок\n1. Текст.",
            stripArticleHeading("Статья 7. Заголовок\n1. Текст.", "7", null)
        )
    }
}
