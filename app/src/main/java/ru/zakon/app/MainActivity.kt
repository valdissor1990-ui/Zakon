package ru.zakon.app

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ContentUpdateScheduler.schedule(applicationContext)
        setContent {
            val store = remember { LegalStore.getInstance(applicationContext) }
            MaterialTheme(colorScheme = LegalColors) { ZakonApp(store) }
        }
    }
}

private val GlassBorder = Color.White.copy(alpha = 0.40f)
private val GlassDark = Color(0xFF0D1B2A).copy(alpha = 0.82f)
private val TextOnDark = Color(0xFFF5F7FA)
private val TextMutedOnDark = Color(0xFFC5CDD8)
private val TextOnLight = Color(0xFF1A2332)
private val TextMutedOnLight = Color(0xFF5A6577)
private val LightCard = Color(0xFFF3F5F8)
private val LightBorder = Color(0xFFD0D7E2)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ZakonApp(store: LegalStore) {
    val stack = rememberSaveable(
        saver = listSaver<SnapshotStateList<String>, String>(
            save = { it.toList() },
            restore = { it.toMutableStateList() }
        )
    ) { mutableStateListOf("home") }
    val route = stack.last()
    val isHome = route == "home"
    var query by rememberSaveable { mutableStateOf("") }
    val navigate: (String) -> Unit = { stack.add(it) }
    val goHome: () -> Unit = { stack.clear(); stack.add("home") }
    val back: () -> Unit = {
        when {
            stack.size > 1 -> stack.removeAt(stack.lastIndex)
            !isHome -> goHome()
        }
    }
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val scrollIndexMap = remember { mutableStateMapOf<String, Int>() }
    var cabinetBackHandler by remember { mutableStateOf<(() -> Boolean)?>(null) }
    val view = LocalView.current
    var showContentSetup by remember { mutableStateOf(false) }
    var bootstrapDone by remember { mutableStateOf(false) }
    LaunchedEffect(store) {
        val hasContent = withContext(Dispatchers.IO) {
            runCatching { store.ensureBundledContentInstalled() }
                .onFailure { android.util.Log.w("Zakon", "Bundled content install failed", it) }
            store.getDocuments().isNotEmpty()
        }
        bootstrapDone = true
        if (!hasContent) showContentSetup = true
    }
    if (!bootstrapDone) {
        Box(Modifier.fillMaxSize().background(Color.White), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }
    SideEffect {
        @Suppress("ContextCastToActivity")
        val win = (view.context as? android.app.Activity)?.window
        if (win != null) {
            if (route == "cabinet") {
                win.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
            } else {
                win.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
            }
        }
    }

    fun goBack() {
        if (route == "cabinet" && cabinetBackHandler?.invoke() == true) return
        back()
    }

    BackHandler(enabled = drawerState.isOpen) { scope.launch { drawerState.close() } }
    BackHandler(enabled = !isHome && drawerState.isClosed) { goBack() }

    Box(Modifier.fillMaxSize()) {
        if (isHome) {
            Image(
                painter = painterResource(id = R.drawable.grok_1793951493468),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
            Box(
                Modifier.fillMaxSize().background(
                    Brush.verticalGradient(
                        listOf(Color.Black.copy(0.18f), Color.Black.copy(0.10f), Color.Black.copy(0.22f))
                    )
                )
            )
        } else {
            Box(Modifier.fillMaxSize().background(Color.White))
        }

        ModalNavigationDrawer(
            drawerState = drawerState,
            drawerContent = {
                ModalDrawerSheet(
                    drawerContainerColor = GlassDark,
                    drawerContentColor = TextOnDark,
                    modifier = Modifier.width(280.dp)
                ) {
                    Spacer(Modifier.height(28.dp))
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        IconBadge("§", 48.dp)
                        Spacer(Modifier.height(8.dp))
                        Text("ЗаконЪ", color = TextOnDark, fontWeight = FontWeight.Bold, fontSize = 22.sp)
                        Text("Офлайн справочник", color = TextMutedOnDark, fontSize = 13.sp)
                    }
                    Spacer(Modifier.height(20.dp))
                    HorizontalDivider(color = Color.White.copy(0.12f))
                    Spacer(Modifier.height(8.dp))
                    DrawerItem("⌂", "Главная", route == "home") { goHome(); scope.launch { drawerState.close() } }
                    DrawerItem("§", "Кодексы", route == "codes" || route.startsWith("code/")) { navigate("codes"); scope.launch { drawerState.close() } }
                    DrawerItem("◆", "Конституция", route.startsWith("constitution")) { navigate("constitution"); scope.launch { drawerState.close() } }
                    DrawerItem("⚖", "Федеральные законы", route.startsWith("category/law")) { navigate("category/law"); scope.launch { drawerState.close() } }
                    DrawerItem("👤", "Личный кабинет", route == "cabinet") { navigate("cabinet"); scope.launch { drawerState.close() } }
                    DrawerItem("★", "Избранное", route == "favorites") { navigate("favorites"); scope.launch { drawerState.close() } }
                    DrawerItem("⌕", "Поиск", route == "search") { navigate("search"); scope.launch { drawerState.close() } }
                    DrawerItem("⚙", "Настройки", route == "settings") { navigate("settings"); scope.launch { drawerState.close() } }
                    DrawerItem("ℹ", "О приложении", route == "about") { navigate("about"); scope.launch { drawerState.close() } }
                    Spacer(Modifier.weight(1f))
                    Text("v0.1 offline", color = TextMutedOnDark, fontSize = 11.sp, modifier = Modifier.padding(16.dp))
                }
            }
        ) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = if (isHome) Color.Transparent else Color.White,
                            titleContentColor = if (isHome) TextOnDark else TextOnLight,
                            navigationIconContentColor = if (isHome) TextOnDark else TextOnLight
                        ),
                        title = {
                            Text(
                                when {
                                    isHome -> "ЗаконЪ"
                                    route == "codes" -> "Кодексы РФ"
                                    route.startsWith("code/") -> AllRfCodes.find { route.contains(it.id) }?.shortName ?: "Кодекс"
                                    route == "constitution" -> "Конституция РФ"
                                    route == "search" -> "Поиск"
                                    route == "favorites" -> "Избранное"
                                    route == "cabinet" -> "Личный кабинет"
                                    route == "settings" -> "Настройки"
                                    route == "about" -> "О приложении"
                                    route.startsWith("category/") -> "Федеральные законы"
                                    route.startsWith("article/") -> "Статья"
                                    else -> "ЗаконЪ"
                                },
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 18.sp
                            )
                        },
                        navigationIcon = {
                            if (isHome) {
                                Box(
                                    Modifier.size(56.dp).clickable(onClickLabel = "Открыть меню") { scope.launch { drawerState.open() } },
                                    contentAlignment = Alignment.Center
                                ) {
                                    HomeFeatureIconView(HomeFeatureIcon.Menu, size = 24.dp, color = TextOnDark)
                                }
                            } else {
                                Box(
                                    Modifier.size(56.dp).clickable(onClickLabel = "Назад") { goBack() },
                                    contentAlignment = Alignment.Center
                                ) {
                                    HomeFeatureIconView(HomeFeatureIcon.Back, size = 24.dp, color = TextOnLight)
                                }
                            }
                        },
                        actions = {
                            Box(
                                Modifier.size(48.dp).clickable(onClickLabel = "Настройки") { navigate("settings") },
                                contentAlignment = Alignment.Center
                            ) {
                                HomeFeatureIconView(
                                    HomeFeatureIcon.Settings,
                                    size = 22.dp,
                                    color = if (isHome) TextOnDark else TextOnLight
                                )
                            }
                        }
                    )
                },
                containerColor = Color.Transparent
            ) { padding ->
                when {
                    isHome -> HomeGlassScreen(padding) { target ->
                        when (target) {
                            "codes" -> navigate("codes")
                            "constitution" -> navigate("constitution")
                            "laws" -> navigate("category/law")
                            "search" -> navigate("search")
                            "favorites" -> navigate("favorites")
                            "cabinet" -> navigate("cabinet")
                        }
                    }
                    route == "codes" -> CodesMenuScreen(padding, scrollIndexMap) { navigate("code/$it") }
                    route.startsWith("code/") && route.endsWith("/liability") -> {
                        val id = route.removePrefix("code/").removeSuffix("/liability")
                        val code = AllRfCodes.find { it.id == id }
                        if (code != null) LiabilityScreen(code, padding)
                        else PlaceholderLight("Не найдено", padding)
                    }
                    route.startsWith("code/") -> {
                        val id = route.removePrefix("code/")
                        val code = AllRfCodes.find { it.id == id }
                        if (code != null) CodeHubScreen(
                            code = code, padding = padding,
                            onContent = {
                                val docIds = documentIdsForCode(id)
                                if (docIds.isNotEmpty()) navigate("articles/${docIds.joinToString(",")}")
                            },
                            onLiability = { navigate("code/$id/liability") }
                        ) else PlaceholderLight("Не найдено", padding)
                    }
                    route.startsWith("articles/") -> CodeArticlesScreen(store, route.removePrefix("articles/"), padding, scrollIndexMap, route) { navigate("article/$it") }
                    route == "constitution" -> CodeArticlesScreen(store, "ru-constitution", padding, scrollIndexMap, "constitution") { navigate("article/$it") }
                    route == "search" -> SearchScreen(store, query, { query = it }, padding) { navigate("article/$it") }
                    route == "favorites" -> FavoritesScreen(store, padding) { navigate("article/$it") }
                    route == "settings" -> ContentUpdateScreen(store, padding)
                    route == "about" -> AboutScreen(padding)
                    route == "cabinet" -> CabinetScreen(padding) { handler -> cabinetBackHandler = handler }
                    route.startsWith("category/") -> CategoryScreen(store, route.removePrefix("category/"), padding) { navigate("document/$it") }
                    route.startsWith("document/") -> DocumentScreen(store, route.removePrefix("document/"), padding) { navigate("article/$it") }
                    route.startsWith("article/") -> ArticleScreen(store, route.removePrefix("article/"), padding)
                    else -> PlaceholderLight("Экран в разработке", padding)
                }
            }
        }
        if (showContentSetup) {
            AlertDialog(
                onDismissRequest = { showContentSetup = false },
                title = { Text("База законов не загружена") },
                text = {
                    Text(
                        "Правовые документы загружаются отдельно от приложения. Откройте настройки и нажмите «Проверить и обновить». После загрузки чтение и поиск будут работать без интернета."
                    )
                },
                confirmButton = {
                    TextButton(onClick = { showContentSetup = false; navigate("settings") }) {
                        Text("Открыть настройки")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showContentSetup = false }) { Text("Позже") }
                }
            )
        }
    }
}

@Composable
private fun HomeGlassScreen(padding: PaddingValues, onNavigate: (String) -> Unit) {
    Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(0.55f))
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassCard(HomeFeatureIcon.Codes, "Кодексы", Modifier.weight(1f)) { onNavigate("codes") }
                GlassCard(HomeFeatureIcon.Constitution, "Конституция", Modifier.weight(1f)) { onNavigate("constitution") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassCard(HomeFeatureIcon.Laws, "Федеральные\nзаконы", Modifier.weight(1f)) { onNavigate("laws") }
                GlassCard(HomeFeatureIcon.Search, "Поиск", Modifier.weight(1f)) { onNavigate("search") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GlassCard(HomeFeatureIcon.Favorites, "Избранное", Modifier.weight(1f)) { onNavigate("favorites") }
                GlassCard(HomeFeatureIcon.Cabinet, "Личный\nкабинет", Modifier.weight(1f)) { onNavigate("cabinet") }
            }
        }
        Spacer(Modifier.weight(0.22f))
    }
}

@Composable
private fun CodesMenuScreen(padding: PaddingValues, scrollIndexMap: MutableMap<String, Int>, onCodeClick: (String) -> Unit) {
    val key = "codes_menu"
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val initial = scrollIndexMap[key] ?: 0
    val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = initial)
    LaunchedEffect(gridState.isScrollInProgress) { if (!gridState.isScrollInProgress) scrollIndexMap[key] = gridState.firstVisibleItemIndex }
    DisposableEffect(Unit) { onDispose { scrollIndexMap[key] = gridState.firstVisibleItemIndex } }
    Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 14.dp, vertical = 10.dp)) {
        Text("Основные кодексы Российской Федерации", color = TextMutedOnLight, fontSize = 13.sp, modifier = Modifier.padding(bottom = 10.dp))
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            state = gridState,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 28.dp)
        ) {
            items(AllRfCodes, key = { it.id }) { code ->
                val bmp = remember(code.id) { CodeIcons.bitmapFor(ctx, code.id) }
                CodeBookCard(
                    title = code.shortName,
                    symbol = code.symbol,
                    bitmap = bmp,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { onCodeClick(code.id) }
                )
            }
        }
    }
}

@Composable
private fun CodeBookCard(
    title: String,
    symbol: String,
    bitmap: android.graphics.Bitmap?,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier.clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier
                .fillMaxWidth(0.70f)
                .aspectRatio(0.68f)
                .shadow(4.dp, RoundedCornerShape(5.dp))
                .clip(RoundedCornerShape(5.dp))
                .background(Color(0xFF2A1810))
                .border(1.dp, Color(0xFFC9A227).copy(alpha = 0.55f), RoundedCornerShape(5.dp))
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = title,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    IconBadge(symbol, 26.dp)
                }
            }
            Box(
                Modifier
                    .fillMaxHeight()
                    .width(5.dp)
                    .align(Alignment.CenterStart)
                    .background(
                        Brush.horizontalGradient(
                            listOf(Color(0xFF0D0705), Color(0xFF3D2418).copy(alpha = 0.9f), Color.Transparent)
                        )
                    )
            )
        }
        Spacer(Modifier.height(4.dp))
        Text(
            title,
            color = TextOnLight,
            fontWeight = FontWeight.SemiBold,
            fontSize = 11.sp,
            lineHeight = 13.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun CodeArticlesScreen(store: LegalStore, documentId: String, padding: PaddingValues, scrollIndexMap: MutableMap<String, Int>, scrollKey: String, onArticle: (String) -> Unit) {
    var articles by remember { mutableStateOf<List<LegalArticle>>(emptyList()) }
    var title by remember { mutableStateOf("") }
    val initial = scrollIndexMap[scrollKey] ?: 0
    val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = initial)
    LaunchedEffect(documentId) {
        val docIds = documentId.split(',').filter { it.isNotBlank() }
        val loaded = withContext(Dispatchers.IO) {
            val docs = docIds.mapNotNull { store.getDocument(it) }
            val list = docIds.flatMap { store.getArticles(it) }
            (docs.joinToString(" / ") { it.title }.ifBlank { documentId }) to list
        }
        title = loaded.first
        articles = loaded.second
    }
    LaunchedEffect(gridState.isScrollInProgress) { if (!gridState.isScrollInProgress) scrollIndexMap[scrollKey] = gridState.firstVisibleItemIndex }
    DisposableEffect(Unit) { onDispose { scrollIndexMap[scrollKey] = gridState.firstVisibleItemIndex } }
    Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 12.dp)) {
        Text(title, color = TextOnLight, fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.padding(vertical = 8.dp))
        LazyVerticalGrid(
            columns = GridCells.Fixed(1),
            state = gridState,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            items(articles, key = { it.id }) { a ->
                Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(LightCard).border(1.dp, LightBorder, RoundedCornerShape(10.dp)).clickable { onArticle(a.id) }.padding(12.dp)
                ) {
                    Text(
                        buildString {
                            if (a.number.isNotBlank()) append("ст. ${a.number}")
                            val t = a.title?.trim().orEmpty()
                            if (t.isNotEmpty()) {
                                if (isNotEmpty()) append(" — ")
                                append(t)
                            }
                            if (isEmpty()) append(a.id)
                        },
                        color = TextOnLight, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun GlassCard(icon: HomeFeatureIcon, title: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(
        modifier
            .height(118.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Brush.verticalGradient(listOf(Color.White.copy(0.28f), Color.White.copy(0.10f))))
            .border(1.2.dp, Color.White.copy(0.55f), RoundedCornerShape(18.dp))
            .shadow(10.dp, RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .padding(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        HomeFeatureIconView(icon, size = 42.dp, color = Color(0xFFFFE0A0))
        Spacer(Modifier.height(10.dp))
        Text(title, color = TextOnDark, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, textAlign = TextAlign.Center, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

internal fun documentIdsForCode(id: String): List<String> = when (id) {
    "gk" -> listOf("ru-civil-code-part-1", "ru-civil-code-part-2", "ru-civil-code-part-3", "ru-civil-code-part-4")
    "uk" -> listOf("ru-criminal-code")
    "upk" -> listOf("ru-criminal-procedure-code")
    "gpk" -> listOf("ru-civil-procedure-code")
    "apk" -> listOf("ru-arbitration-procedure-code")
    "koap" -> listOf("ru-administrative-offences-code")
    "tk" -> listOf("ru-labour-code")
    "sk" -> listOf("ru-family-code")
    "zhk" -> listOf("ru-housing-code")
    "zk" -> listOf("ru-land-code")
    "grk" -> listOf("ru-urban-planning-code")
    "nk" -> listOf("ru-tax-code-part-1", "ru-tax-code-part-2")
    "bk" -> listOf("ru-budget-code")
    "vk" -> listOf("ru-water-code")
    "lk" -> listOf("ru-forest-code")
    "air" -> listOf("ru-air-code")
    "ktm" -> listOf("ru-merchant-shipping-code")
    "kas" -> listOf("ru-code-of-administrative-judicial-procedure")
    "uik" -> listOf("ru-penal-execution-code")
    else -> emptyList()
}

@Composable
private fun CodeHubScreen(code: RfCode, padding: PaddingValues, onContent: () -> Unit, onLiability: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(code.fullName, color = TextOnLight, fontWeight = FontWeight.Bold, fontSize = 17.sp, lineHeight = 22.sp)
        if (code.overview.isNotBlank()) Text(code.overview, color = TextMutedOnLight, fontSize = 13.sp, lineHeight = 19.sp)
        HubActionTile(
            symbol = code.symbol,
            title = "${code.shortName} — полностью",
            subtitle = "Все статьи кодекса",
            onClick = onContent
        )
        if (code.hasLiability) {
            HubActionTile(
                symbol = "⚖",
                title = "Ответственность по ${code.shortName}",
                subtitle = "Наказания и виды ответственности",
                onClick = onLiability
            )
        }
        Text("Справочный характер. Сверяйте с официальными источниками.", color = TextMutedOnLight, fontSize = 11.sp)
    }
}

@Composable
private fun HubActionTile(symbol: String, title: String, subtitle: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(LightCard)
            .border(1.dp, LightBorder, RoundedCornerShape(14.dp)).clickable(onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconBadge(symbol, 40.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = TextOnLight, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text(subtitle, color = TextMutedOnLight, fontSize = 12.sp)
        }
        Text("›", color = Color(0xFF8B6914), fontSize = 22.sp)
    }
}

@Composable
private fun LiabilityScreen(code: RfCode, padding: PaddingValues) {
    Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Ответственность по ${code.shortName}", color = TextOnLight, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        if (code.liabilityItems.isEmpty()) {
            Text("Материалы будут доступны после публикации и загрузки проверенной правовой базы.", color = TextMutedOnLight)
        } else {
            code.liabilityItems.forEach { item ->
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(LightCard)
                        .border(1.dp, LightBorder, RoundedCornerShape(12.dp)).padding(14.dp)
                ) {
                    Text(item.title, color = TextOnLight, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(item.body, color = TextMutedOnLight, fontSize = 13.sp, lineHeight = 19.sp)
                }
            }
        }
        Text("Справочный характер. Сверяйте с официальными источниками.", color = TextMutedOnLight, fontSize = 11.sp)
    }
}

@Composable
private fun IconBadge(symbol: String, size: androidx.compose.ui.unit.Dp) {
    Box(
        Modifier.size(size).shadow(4.dp, CircleShape).clip(CircleShape)
            .background(Brush.radialGradient(listOf(LegalGold.copy(0.85f), LegalGold.copy(0.35f))))
            .border(1.dp, Color.White.copy(0.3f), CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Text(symbol, color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.42f).sp)
    }
}

@Composable
private fun DrawerItem(icon: String, title: String, selected: Boolean, onClick: () -> Unit) {
    val bg = if (selected) Color.White.copy(0.12f) else Color.Transparent
    val textColor = if (selected) LegalGold else TextOnDark
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp)
            .clip(RoundedCornerShape(12.dp)).background(bg).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(icon, color = textColor, fontSize = 18.sp, modifier = Modifier.width(28.dp))
        Spacer(Modifier.width(10.dp))
        Text(title, color = textColor, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, fontSize = 15.sp)
    }
}

@Composable
private fun PlaceholderLight(msg: String, padding: PaddingValues) {
    Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
        Text(msg, color = TextMutedOnLight, fontSize = 15.sp)
    }
}
