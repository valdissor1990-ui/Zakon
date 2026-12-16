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
    fun keepsHeadingWhenTitleIsBlank() {
        assertEquals(
            "Заголовок\n1. Текст.",
            stripArticleHeading("Статья 7. Заголовок\n1. Текст.", "7", null)
        )
    }
}
