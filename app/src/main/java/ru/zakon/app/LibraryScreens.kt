package ru.zakon.app

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private data class LibrarySection(val title: String, val subtitle: String, val symbol: String, val kind: String)

@Composable
internal fun DocumentsScreen(
    store: LegalStore,
    padding: PaddingValues,
    onOpen: (String) -> Unit,
    onConstructor: () -> Unit,
    onSection: (String) -> Unit
) {
    var docs by remember { mutableStateOf<List<LegalDocument>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(store) {
        loading = true
        try {
            docs = withContext(Dispatchers.IO) { store.getDocuments() }
            loadError = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            loadError = error.localizedMessage ?: "Не удалось прочитать локальную базу."
        } finally {
            loading = false
        }
    }
    val sections = listOf(
        LibrarySection("Кодексы", "ГК, УК, КоАП и другие", "§", "code"),
        LibrarySection("Федеральные законы", "Основные законы РФ", "⚖", "law"),
        LibrarySection("Конституция", "Основной закон государства", "◆", "constitution"),
        LibrarySection("Документы", "Вся правовая библиотека", "▤", "all")
    )

    BoxWithConstraints(Modifier.fillMaxSize().padding(padding)) {
        val columns = when {
            maxWidth >= 1100.dp -> 4
            maxWidth >= 700.dp -> 3
            else -> 2
        }
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = LegalNavy),
                    border = BorderStroke(1.dp, LegalGold.copy(alpha = 0.75f))
                ) {
                    Column(Modifier.padding(22.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("РОССИЙСКАЯ ФЕДЕРАЦИЯ", color = LegalGold, style = MaterialTheme.typography.labelSmall, letterSpacing = 1.8.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.weight(1f))
                            Text("⚖", color = LegalGold, fontSize = 27.sp)
                        }
                        Text("ЗаконЪ", color = Color.White, style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold)
                        Text("Законодательство России\nв единой офлайн-библиотеке", color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
                        Text("Тексты законов • редакции • поиск", color = Color(0xFFD7DEE7), style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = onConstructor, border = BorderStroke(1.dp, LegalGold), colors = ButtonDefaults.outlinedButtonColors(contentColor = LegalGold)) { Text("Конструктор документов") }
                        }
                    }
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Разделы библиотеки", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("Выберите тип нормативного документа", color = LegalMuted, style = MaterialTheme.typography.bodySmall)
                }
            }
            item {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 220.dp, max = if (columns == 2) 360.dp else 520.dp),
                    userScrollEnabled = false,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(sections) { section -> LibraryTile(section) { onSection(section.kind) } }
                }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Все документы", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(if (loading) "Загрузка каталога…" else "В базе: ${docs.size}", color = LegalMuted, style = MaterialTheme.typography.bodySmall)
                    }
                    Text("ОФЛАЙН", color = LegalGold, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                }
            }
            if (loading) {
                item { LinearProgressIndicator(Modifier.fillMaxWidth(), color = LegalGold) }
            } else if (loadError != null) {
                item { EmptyContent(message = "Не удалось загрузить каталог: $loadError") }
            } else if (docs.isEmpty()) {
                item { EmptyContent() }
            } else {
                items(docs, key = { it.id }) { doc -> DocumentCard(doc) { onOpen(doc.id) } }
            }
        }
    }
}

@Composable
private fun LibraryTile(section: LibrarySection, onClick: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth().height(132.dp).clickable(onClick = onClick),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = LegalSurface),
        border = BorderStroke(1.dp, LegalGold.copy(alpha = 0.72f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(Modifier.fillMaxSize().padding(14.dp), verticalArrangement = Arrangement.SpaceBetween) {
            Text(section.symbol, color = LegalGold, fontSize = 26.sp)
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(section.title, color = LegalNavy, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                Text(section.subtitle, color = LegalMuted, style = MaterialTheme.typography.labelSmall, lineHeight = 15.sp)
            }
        }
    }
}

@Composable
internal fun CategoryScreen(
    store: LegalStore,
    kind: String,
    padding: PaddingValues,
    onOpen: (String) -> Unit
) {
    var documents by remember { mutableStateOf<List<LegalDocument>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(kind, store) {
        loading = true
        try {
            documents = withContext(Dispatchers.IO) { store.getDocuments() }
            error = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            error = failure.localizedMessage ?: "Не удалось загрузить документы."
        } finally {
            loading = false
        }
    }

    val title = when (kind) {
        "code" -> "Кодексы Российской Федерации"
        "law" -> "Федеральные законы"
        "constitution" -> "Конституция Российской Федерации"
        else -> "Все документы"
    }
    val filtered = when (kind) {
        "code" -> documents.filter {
            it.documentType.contains("кодекс", ignoreCase = true) ||
                it.title.contains("кодекс", ignoreCase = true)
        }
        "law" -> documents.filter {
            it.documentType.contains("закон", ignoreCase = true) ||
                it.title.contains("федеральный закон", ignoreCase = true)
        }
        "constitution" -> documents.filter { it.title.contains("конституц", ignoreCase = true) }
        else -> documents
    }

    Column(
        Modifier.fillMaxSize().padding(padding).padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = LegalNavy)
        when {
            loading -> CircularProgressIndicator(color = LegalGold)
            error != null -> Text("Ошибка загрузки: $error", color = MaterialTheme.colorScheme.error)
            filtered.isEmpty() -> EmptyContent(
                if (documents.isEmpty()) null else "В этом разделе пока нет документов."
            )
            else -> LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                items(filtered, key = { it.id }) { doc -> DocumentCard(doc) { onOpen(doc.id) } }
            }
        }
    }
}

@Composable
private fun DocumentCard(doc: LegalDocument, onClick: () -> Unit) {
    val context = LocalContext.current
    val iconBmp = remember(doc.id) { CodeIcons.bitmapFor(context, doc.id) }
    Card(
        Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = LegalSurface),
        border = BorderStroke(1.dp, LegalLine),
        elevation = CardDefaults.cardElevation(1.dp)
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            if (iconBmp != null) {
                Image(
                    bitmap = iconBmp.asImageBitmap(),
                    contentDescription = doc.title,
                    modifier = Modifier.size(48.dp),
                    contentScale = ContentScale.Fit
                )
            } else {
                Box(Modifier.size(42.dp).background(LegalNavy, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                    Text("§", color = LegalGold, fontSize = 23.sp, fontWeight = FontWeight.Bold)
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(doc.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = LegalNavy)
                Text(listOf(doc.documentType, doc.number, doc.legalStatus).filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = LegalMuted)
            }
            Text("›", color = LegalGold, fontSize = 28.sp)
        }
    }
}

@Composable
internal fun SearchScreen(store: LegalStore, query: String, onQuery: (String) -> Unit, padding: PaddingValues, onOpen: (String) -> Unit) {
    var hits by remember { mutableStateOf<List<SearchHit>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().padding(padding).padding(18.dp)) {
        Text("Поиск по законодательству", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        Text("Название документа, номер статьи или фраза из текста", color = LegalMuted, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(14.dp))
        OutlinedTextField(
            value = query, onValueChange = onQuery, modifier = Modifier.fillMaxWidth(),
            label = { Text("Что ищем?") }, singleLine = true,
            shape = RoundedCornerShape(16.dp)
        )
        LaunchedEffect(query, store) {
            val term = query.trim()
            if (term.isBlank()) {
                hits = emptyList()
                searchError = null
                searching = false
            } else {
                searching = true
                try {
                    delay(250)
                    hits = withContext(Dispatchers.IO) { store.search(term) }
                    searchError = null
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    hits = emptyList()
                    searchError = error.localizedMessage ?: "Ошибка поиска по локальной базе."
                } finally {
                    searching = false
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        when {
            query.isBlank() -> Text("Поиск работает по установленной локальной правовой базе.")
            searching -> CircularProgressIndicator(color = LegalGold)
            searchError != null -> Text("Не удалось выполнить поиск: $searchError", color = MaterialTheme.colorScheme.error)
            hits.isEmpty() -> Text("Совпадений нет. Проверьте запрос или установите выпуск правовой базы.")
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                items(hits, key = { it.articleId }) { hit ->
                    Card(
                        Modifier.fillMaxWidth().clickable { onOpen(hit.articleId) },
                        colors = CardDefaults.cardColors(containerColor = LegalSurface),
                        border = BorderStroke(1.dp, LegalLine), shape = RoundedCornerShape(14.dp)
                    ) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text(hit.documentTitle, color = LegalMuted, style = MaterialTheme.typography.labelMedium)
                            Text("Статья ${hit.articleNumber}" + (hit.articleTitle?.let { " — $it" } ?: ""), fontWeight = FontWeight.Bold)
                            Text(hit.preview, style = MaterialTheme.typography.bodySmall, color = LegalMuted, maxLines = 3)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun DocumentScreen(store: LegalStore, id: String, padding: PaddingValues, onOpen: (String) -> Unit) {
    var doc by remember { mutableStateOf<LegalDocument?>(null) }
    var articles by remember { mutableStateOf<List<LegalArticle>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(id, store) {
        loading = true
        try {
            val pair = withContext(Dispatchers.IO) { store.getDocument(id) to store.getArticles(id) }
            doc = pair.first
            articles = pair.second
            loadError = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            loadError = error.localizedMessage ?: "Не удалось прочитать документ."
        } finally {
            loading = false
        }
    }
    Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 18.dp, vertical = 16.dp)) {
        when {
            loading -> CircularProgressIndicator(color = LegalGold)
            loadError != null -> Text("Ошибка загрузки документа: $loadError", color = MaterialTheme.colorScheme.error)
            doc == null -> Text("Документ не найден в установленной базе.")
            else -> {
                val currentDoc = requireNotNull(doc)
                val verificationLabel = when (currentDoc.verificationStatus) {
                    "single_source" -> "один официальный источник (сверка не проводилась)"
                    "approved" -> "сверено с несколькими источниками"
                    "unverified" -> "не проверено"
                    else -> currentDoc.verificationStatus
                }
                Text(currentDoc.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = LegalNavy)
                Spacer(Modifier.height(8.dp))
                Surface(color = LegalSurface, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, LegalLine)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Статус: ${currentDoc.legalStatus}", style = MaterialTheme.typography.bodySmall)
                        Text("Проверка источников: $verificationLabel", style = MaterialTheme.typography.bodySmall, color = LegalMuted)
                        currentDoc.effectiveFrom?.let {
                            Text("Редакция действует с: $it", style = MaterialTheme.typography.bodySmall, color = LegalMuted)
                        }
                        currentDoc.verifiedAt?.let {
                            Text("Дата проверки: $it", style = MaterialTheme.typography.bodySmall, color = LegalMuted)
                        }
                        currentDoc.sourceRevision?.let {
                            Text("Источник: $it", style = MaterialTheme.typography.bodySmall, color = LegalMuted)
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
                Text("Оглавление", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                if (articles.isEmpty()) Text("В этом документе пока нет загруженных статей.")
                else LazyColumn(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    items(articles, key = { it.id }) { article ->
                        Card(
                            Modifier.fillMaxWidth().clickable { onOpen(article.id) },
                            colors = CardDefaults.cardColors(containerColor = LegalSurface),
                            border = BorderStroke(1.dp, LegalLine), shape = RoundedCornerShape(12.dp)
                        ) {
                            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(article.number, color = LegalGold, fontWeight = FontWeight.Bold, modifier = Modifier.widthIn(min = 62.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("Статья ${article.number}", fontWeight = FontWeight.SemiBold)
                                    article.title?.let { Text(it, color = LegalMuted, style = MaterialTheme.typography.bodySmall) }
                                }
                                Text("›", color = LegalGold, fontSize = 24.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Packs repeat the article heading inside the body ("Статья 23. ..."), while the
 * screen already renders the number and title. Strip only the duplicated head;
 * the rest of the norm is returned unchanged.
 */
internal fun stripArticleHeading(body: String, number: String, title: String?): String {
    val prefix = Regex(
        // The trailing lookahead keeps "Статья 5" from eating "Статья 50".
        "^\\s*Статья\\s+" + Regex.escape(number) + "(?!\\d)\\s*\\.?\\s*",
        RegexOption.IGNORE_CASE
    )
    val match = prefix.find(body) ?: return body
    val rest = body.substring(match.range.last + 1).trimStart()
    val heading = title?.trim().orEmpty()
    if (heading.isEmpty()) return rest
    val covered = matchedHeadingEnd(rest, heading) ?: return rest
    return rest.substring(covered).trimStart()
}

/**
 * End of the [rest] prefix that repeats [heading], treating any whitespace run
 * as equal: packs wrap long headings across lines. Null when it does not match.
 */
private fun matchedHeadingEnd(rest: String, heading: String): Int? {
    var i = 0
    var j = 0
    while (j < heading.length) {
        if (heading[j].isWhitespace()) {
            if (i == 0 || i >= rest.length || !rest[i].isWhitespace()) return null
            while (j < heading.length && heading[j].isWhitespace()) j++
            while (i < rest.length && rest[i].isWhitespace()) i++
        } else {
            if (i >= rest.length || !rest[i].equals(heading[j], ignoreCase = true)) return null
            i++
            j++
        }
    }
    val next = rest.getOrNull(i)
    return if (next != null && next.isLetterOrDigit()) null else i
}

@Composable
internal fun ArticleScreen(
    store: LegalStore,
    id: String,
    padding: PaddingValues
) {
    var article by remember { mutableStateOf<LegalArticle?>(null) }
    var loading by remember { mutableStateOf(true) }
    var loadError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(id, store) {
        loading = true
        try {
            article = withContext(Dispatchers.IO) { store.getArticle(id) }
            loadError = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            loadError = error.localizedMessage ?: "Не удалось прочитать статью."
        } finally {
            loading = false
        }
    }
    Column(
        Modifier.fillMaxSize().padding(padding).padding(horizontal = 18.dp, vertical = 16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        when {
            loading -> CircularProgressIndicator(color = LegalGold)
            loadError != null -> Text("Ошибка: $loadError", color = MaterialTheme.colorScheme.error)
            article == null -> Text("Статья не найдена.")
            else -> {
                val currentArticle = requireNotNull(article)
                val context = LocalContext.current
                val favorites = remember { context.getSharedPreferences("zakon_favorites", Context.MODE_PRIVATE) }
                var isFavorite by remember(id) { mutableStateOf(id in favorites.getStringSet("ids", emptySet()).orEmpty()) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Статья ${currentArticle.number}", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = LegalNavy, modifier = Modifier.weight(1f))
                    TextButton(onClick = {
                        val next = isFavorite
                        favorites.edit().putStringSet("ids", favorites.getStringSet("ids", emptySet()).orEmpty().let { if (next) it - id else it + id }).apply()
                        isFavorite = !next
                    }) {
                        Text(if (isFavorite) "★ В избранном" else "☆ В избранное")
                    }
                }
                currentArticle.title?.let { Text(it, style = MaterialTheme.typography.titleMedium, color = LegalMuted) }
                Spacer(Modifier.height(8.dp))
                Text(stripArticleHeading(currentArticle.body, currentArticle.number, currentArticle.title), style = MaterialTheme.typography.bodyLarge, lineHeight = 24.sp)
                Spacer(Modifier.height(16.dp))
                Text("Справочный текст. Для юридически значимых действий используйте актуальные официальные источники.", color = LegalMuted, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
internal fun FavoritesScreen(
    store: LegalStore,
    padding: PaddingValues,
    onArticleClick: (String) -> Unit
) {
    val context = LocalContext.current
    var articles by remember { mutableStateOf<List<LegalArticle>?>(null) }
    LaunchedEffect(store) {
        articles = withContext(Dispatchers.IO) {
            context.getSharedPreferences("zakon_favorites", Context.MODE_PRIVATE)
                .getStringSet("ids", emptySet()).orEmpty()
                .mapNotNull { runCatching { store.getArticle(it) }.getOrNull() }
        }
    }
    Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text("Избранные статьи", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = LegalNavy)
        Spacer(Modifier.height(10.dp))
        when {
            articles == null -> CircularProgressIndicator(color = LegalGold)
            articles!!.isEmpty() -> Text("Пока ничего не сохранено. Откройте статью и нажмите «☆ В избранное».", color = LegalMuted)
            else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(articles!!, key = { it.id }) { article ->
                    Surface(
                        modifier = Modifier.fillMaxWidth().clickable { onArticleClick(article.id) },
                        shape = RoundedCornerShape(10.dp), color = LegalSurface, border = BorderStroke(1.dp, LegalLine)
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Text("Статья ${article.number}", fontWeight = FontWeight.SemiBold, color = LegalNavy)
                            article.title?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = LegalMuted) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyContent(message: String? = null) {
    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("§", color = LegalGold, fontSize = 40.sp)
        Spacer(Modifier.height(8.dp))
        Text(message ?: "В локальной базе пока нет документов.", color = LegalMuted)
        Text("Тексты загружаются из встроенного пакета или обновлений. Вымышленные нормы не показываются.", color = LegalMuted)
    }
}
