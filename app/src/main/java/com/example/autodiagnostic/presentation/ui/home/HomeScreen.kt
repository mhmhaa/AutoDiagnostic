package com.example.autodiagnostic.presentation.ui.home

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.autodiagnostic.presentation.viewmodel.HomeUiState
import com.example.autodiagnostic.presentation.viewmodel.HomeViewModel
import com.example.autodiagnostic.data.VehicleAppearance
import com.example.autodiagnostic.presentation.ui.cars.AddVehicleEmblem
import com.example.autodiagnostic.presentation.ui.cars.VehicleIllustration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val Ink = Color(0xFF0D213F)
private val Muted = Color(0xFF516582)
private val Blue = Color(0xFF174983)
private val Page = Color(0xFFF0F4FC)
private val Glass = Color.White.copy(alpha = 0.84f)
private val Badge = Color(0xFFDCE9FC)
private val Green = Color(0xFF187B56)
private val Mint = Color(0xFFDAF4E9)
private val Amber = Color(0xFF80511D)
private val Sand = Color(0xFFFFEED7)
private val CardShape = RoundedCornerShape(25.dp)
private val ShortcutBadgeSize = 44.dp
private val ShortcutIconGap = 7.dp
private val Night = Brush.horizontalGradient(listOf(Color(0xFF082141), Color(0xFF244164)))
private val Russian = Locale.forLanguageTag("ru-RU")

@Composable
internal fun HomeScreen(
    onOpenCars: () -> Unit,
    onOpenSessions: () -> Unit,
    onOpenSession: (String) -> Unit,
    onCreateSession: () -> Unit,
    onViewCar: (String) -> Unit,
    onAddCar: () -> Unit,
    onOpenAccount: () -> Unit,
    onMore: () -> Unit,
    scrollRequest: Int,
    viewModel: HomeViewModel = viewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val scroll = rememberScrollState()
    LaunchedEffect(scrollRequest) { if (scrollRequest != 0) scroll.animateScrollTo(0) }
    val openLatest = { state.lastSession?.let { onOpenSession(it.id) } ?: onOpenSessions() }

    Box(Modifier.fillMaxSize().background(Page)) {
        HomeBackdrop()
        BoxWithConstraints(
            Modifier.fillMaxSize().statusBarsPadding(),
            contentAlignment = Alignment.TopCenter
        ) {
            val compact = maxHeight < 700.dp
            val artworkHeight = if (compact) 123.dp else 138.dp
            Column(
                Modifier.widthIn(max = 520.dp).fillMaxWidth().verticalScroll(scroll)
                    .padding(horizontal = 22.dp).padding(top = if (compact) 20.dp else 30.dp, bottom = 10.dp)
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    RoundAction(DashboardGlyph.Person, "Открыть профиль", onOpenAccount)
                    RoundAction(DashboardGlyph.Settings, "Настройки", onMore)
                }
                Spacer(Modifier.height(if (compact) 18.dp else 22.dp))
                Text("Добро пожаловать!", fontSize = 17.sp, color = Muted, fontWeight = FontWeight.Medium)
                Text(
                    "CarDiagnostics", fontSize = 32.sp, lineHeight = 38.sp,
                    color = Ink, fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.75).sp
                )
                Spacer(Modifier.height(5.dp))
                Text(
                    "Проверьте состояние\nвашего автомобиля",
                    fontSize = 15.sp, lineHeight = 19.sp, color = Muted
                )
                HomeVehicles(state, artworkHeight, viewModel::selectCar, onViewCar, onAddCar)
                Spacer(Modifier.height(if (compact) 12.dp else 16.dp))
                DiagnoseButton(onCreateSession)
                Spacer(Modifier.height(19.dp))
                VehicleCard(state) { state.car?.let { onViewCar(it.id) } ?: onAddCar() }
                Spacer(Modifier.height(17.dp))
                SessionCard(state, openLatest)
                Spacer(Modifier.height(17.dp))
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val stacked = maxWidth < 350.dp || LocalDensity.current.fontScale > 1.10f
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        ShortcutCard(
                            title = "Проверка\nузлов", subtitle = "Запись и анализ звука",
                            glyph = DashboardGlyph.Engine, stacked = stacked,
                            onClick = onCreateSession, modifier = Modifier.weight(1f).fillMaxHeight()
                        )
                        ShortcutCard(
                            title = "История\nдиагностик", subtitle = "Прошлые результаты",
                            glyph = DashboardGlyph.Bars, stacked = stacked,
                            onClick = onOpenSessions, modifier = Modifier.weight(1f).fillMaxHeight()
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DashboardSettings(onDismiss: () -> Unit, onOpenAccount: () -> Unit, onOpenPrivacy: () -> Unit) {
    val context = LocalContext.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xFFF5F8FE)
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 24.dp)) {
            Text("Настройки", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Ink)
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button) { onOpenAccount() }.padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Аккаунт и синхронизация", fontSize = 16.sp, color = Ink)
                DashboardIcon(DashboardGlyph.Arrow, Blue, 20.dp)
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button, onClick = onOpenPrivacy).padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Политика конфиденциальности", fontSize = 16.sp, color = Ink)
                DashboardIcon(DashboardGlyph.Arrow, Blue, 20.dp)
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Button) {
                        onDismiss()
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                        )
                    }.padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Разрешения приложения", fontSize = 16.sp, color = Ink)
                DashboardIcon(DashboardGlyph.Arrow, Blue, 20.dp)
            }
            HorizontalDivider(color = Badge)
            Text("Аудиозаписи хранятся на этом устройстве.", Modifier.padding(top = 15.dp),
                fontSize = 14.sp, color = Muted)
        }
    }
}

@Composable
private fun BoxScope.HomeBackdrop() {
    Canvas(Modifier.matchParentSize()) {
        val w = size.width
        val h = size.height
        drawRect(Brush.verticalGradient(listOf(Color(0xFFE2ECFB), Color(0xFFF7F9FE), Page), endY = h * 0.74f))
        drawRect(Brush.radialGradient(listOf(Color(0xFFBCCFEE), Color.Transparent),
            center = Offset(w * 0.94f, h * 0.12f), radius = w * 0.88f))
        drawPath(Path().apply {
            moveTo(w * 0.55f, 0f)
            cubicTo(w * 0.55f, h * 0.10f, w * 0.58f, h * 0.16f, w * 0.82f, h * 0.16f)
            cubicTo(w * 0.97f, h * 0.16f, w, h * 0.19f, w, h * 0.22f)
            lineTo(w, 0f)
            close()
        }, Color.White.copy(alpha = 0.19f))
    }
}

@Composable
private fun HomeVehicles(
    state: HomeUiState,
    height: androidx.compose.ui.unit.Dp,
    onSelect: (String) -> Unit,
    onView: (String) -> Unit,
    onAdd: () -> Unit
) {
    val cars = state.cars
    if (cars.isEmpty()) {
        Box(
            Modifier.fillMaxWidth().height(height)
                .clip(CardShape).clickable(enabled = !state.isLoading, onClick = onAdd, role = Role.Button)
                .semantics { contentDescription = "Добавить автомобиль" },
            contentAlignment = Alignment.Center
        ) { if (!state.isLoading) AddVehicleEmblem() }
        return
    }

    key(cars.map { it.id }) {
        val selected = cars.indexOfFirst { it.id == state.car?.id }.coerceAtLeast(0)
        val pager = rememberPagerState(initialPage = selected) { cars.size }
        LaunchedEffect(pager) {
            if (pager.currentPage != selected) pager.scrollToPage(selected)
            snapshotFlow { pager.settledPage }.collect { index -> onSelect(cars[index].id) }
        }
        HorizontalPager(pager, Modifier.fillMaxWidth(), key = { cars[it].id }) { index ->
            val car = cars[index]
            HeroArt(
                Modifier.fillMaxWidth().height(height).clip(CardShape)
                    .clickable(onClick = { onView(car.id) }, role = Role.Button)
                    .semantics { contentDescription = "Открыть ${car.make} ${car.model}" },
                state.appearances[car.id] ?: VehicleAppearance()
            )
        }
        if (cars.size > 1) {
            Text(
                "${pager.currentPage + 1} из ${cars.size}",
                Modifier.fillMaxWidth(), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                fontSize = 12.sp, color = Muted, fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun HeroArt(modifier: Modifier, appearance: VehicleAppearance) {
    Box(modifier) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            val orbitCenter = Offset(w * 0.71f, h * 0.49f)
            drawCircle(Color(0xFFCCE0F8).copy(alpha = 0.51f), w * 0.27f, orbitCenter)
            for (radius in listOf(0.13f, 0.20f, 0.25f)) {
                drawCircle(Color.White.copy(alpha = 0.6f), w * radius, orbitCenter, style = Stroke(width = 1.4.dp.toPx()))
            }
            val skyline = Color(0xFFD6E5F8).copy(alpha = 0.61f)
            listOf(
                floatArrayOf(0.00f, 0.50f, 0.14f),
                floatArrayOf(0.14f, 0.25f, 0.07f),
                floatArrayOf(0.23f, 0.39f, 0.10f),
                floatArrayOf(0.87f, 0.57f, 0.14f),
                floatArrayOf(0.96f, 0.41f, 0.11f)
            ).forEach { (left, top, width) ->
                drawRoundRect(skyline, Offset(w * left, h * top),
                    Size(w * width, h * (0.90f - top)), CornerRadius(w * width / 2))
            }
            drawOval(Color(0xFFD6E6FA).copy(alpha = 0.6f),
                topLeft = Offset(w * 0.02f, h * 0.82f), size = Size(w * 0.96f, h * 0.10f))
        }
        VehicleIllustration(
            appearance,
            Modifier.align(Alignment.BottomCenter).fillMaxSize().padding(bottom = 2.dp)
        )
        Box(Modifier.align(Alignment.TopEnd).padding(top = 2.dp, end = 7.dp)) {
            DashboardIcon(DashboardGlyph.Wave, Color.White.copy(alpha = 0.72f), 36.dp)
        }
    }
}

@Composable
private fun RoundAction(glyph: DashboardGlyph, label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(44.dp).clip(CircleShape).background(Glass)
            .clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) { DashboardIcon(glyph, Ink, 23.dp) }
}

@Composable
private fun DiagnoseButton(onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 59.dp)
            .shadow(11.dp, CircleShape, ambientColor = Blue, spotColor = Blue)
            .clip(CircleShape).background(Night).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 17.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        DashboardIcon(DashboardGlyph.Wave, Color.White, 30.dp)
        Text("Начать диагностику", Modifier.weight(1f).padding(horizontal = 13.dp),
            color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 18.sp, lineHeight = 21.sp)
        Box(Modifier.size(35.dp).clip(CircleShape).background(Color.White), contentAlignment = Alignment.Center) {
            DashboardIcon(DashboardGlyph.Arrow, Ink, 20.dp)
        }
    }
}

@Composable
private fun VehicleCard(state: HomeUiState, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(CardShape)
            .background(Brush.horizontalGradient(listOf(Color(0xFFE2EDFE), Color(0xFFD5E4FA))))
            .border(1.dp, Color.White.copy(alpha = 0.65f), CardShape)
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 17.dp, vertical = 15.dp)
    ) {
        CardHeading(DashboardGlyph.Car, "Ваш автомобиль")
        Spacer(Modifier.height(5.dp))
        val car = state.car
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                val label = when {
                    state.isLoading -> "Загружаем гараж"
                    car != null -> "${car.make} ${car.model}"
                    else -> "Добавьте автомобиль"
                }
                Text(label, color = Ink, fontSize = 19.sp, lineHeight = 23.sp,
                    fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                car?.year?.let { Text("$it г.", color = Muted, fontSize = 14.sp, lineHeight = 17.sp) }
            }
            if (!state.isLoading) {
                Row(
                    Modifier.padding(start = 8.dp).border(1.dp, Color.White, CircleShape)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val badge = when {
                        car == null -> "Добавить"
                        state.cars.size > 1 -> "${state.cars.size} авто"
                        else -> "В гараже"
                    }
                    DashboardIcon(if (car == null) DashboardGlyph.Arrow else DashboardGlyph.Car, Blue, 17.dp)
                    Text(badge, color = Blue, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun SessionCard(state: HomeUiState, onClick: () -> Unit) {
    val session = state.lastSession
    val result = state.lastResult
    val positive = result?.status == "completed" && result.classId == "healthy"
    val caution = result != null && !positive
    val accent = when {
        positive -> Green
        caution -> Amber
        else -> Blue
    }
    val background = when {
        positive -> Mint
        caution -> Sand
        else -> Badge
    }
    val status = when (result?.status) {
        "completed" -> result.className ?: "Анализ завершён"
        "unknown" -> "Результат неопределён"
        "insufficient_data" -> "Недостаточно данных"
        "model_unavailable" -> "Модель недоступна"
        "processing_error" -> "Ошибка анализа"
        else -> when (session?.status) {
            "recorded", "processed" -> "Запись сохранена"
            "incomplete" -> "Запись прервана"
            "recording" -> "Идёт запись"
            "failed" -> "Ошибка записи"
            else -> if (session == null) "История появится после записи" else "Сеанс создан"
        }
    }
    Box(
        Modifier.fillMaxWidth().clip(CardShape).background(Glass)
            .border(1.dp, Color.White, CardShape).clickable(role = Role.Button, onClick = onClick)
    ) {
        SessionAccent(accent, background)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 100.dp).padding(horizontal = 17.dp, vertical = 15.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(Modifier.weight(1f)) {
                CardHeading(DashboardGlyph.Bars, "Последний сеанс")
                Spacer(Modifier.height(5.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                    DashboardIcon(DashboardGlyph.Clock, Muted, 17.dp)
                    Text(
                        when {
                            state.isLoading -> "Загрузка истории"
                            session == null -> "Сеансов пока нет"
                            else -> sessionDate(session.startedAtUtc)
                        },
                        fontSize = 14.sp, lineHeight = 17.sp, color = Ink
                    )
                }
                if (!state.isLoading) {
                    Text(status, Modifier.padding(start = 24.dp, top = 4.dp), color = accent, fontSize = 12.sp, lineHeight = 15.sp,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            Box(
                Modifier.size(60.dp).background(Color.White.copy(alpha = 0.26f), CircleShape)
                    .border(1.dp, Color.White.copy(alpha = 0.64f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier.size(48.dp).background(
                        Brush.linearGradient(listOf(background, accent.copy(alpha = 0.19f))), CircleShape
                    ),
                    contentAlignment = Alignment.Center
                ) {
                    DashboardIcon(if (positive) DashboardGlyph.Check else DashboardGlyph.Arrow, accent, 25.dp)
                }
            }
        }
    }
}

@Composable
private fun BoxScope.SessionAccent(accent: Color, background: Color) {
    Canvas(Modifier.matchParentSize()) {
        val right = size.width
        val bottom = size.height
        val span = minOf(148.dp.toPx(), right * 0.45f)
        val start = right - span
        val wave = Path().apply {
            moveTo(start, bottom)
            cubicTo(right - span * 0.66f, bottom * 0.84f, right - span * 0.59f, bottom * 0.20f,
                right - span * 0.26f, bottom * 0.15f)
            cubicTo(right - span * 0.16f, bottom * 0.13f, right - span * 0.07f, bottom * 0.18f,
                right, bottom * 0.25f)
            lineTo(right, bottom)
            close()
        }
        drawPath(wave, Brush.linearGradient(
            listOf(Color.Transparent, background.copy(alpha = 0.86f), accent.copy(alpha = 0.07f)),
            start = Offset(start, bottom),
            end = Offset(right, bottom * 0.15f)
        ))
    }
}

private fun sessionDate(raw: String): String = runCatching {
    val date = Instant.parse(raw).atZone(ZoneId.systemDefault())
    if (date.toLocalDate() == LocalDate.now(date.zone)) {
        "Сегодня, ${date.format(DateTimeFormatter.ofPattern("HH:mm", Russian))}"
    } else {
        date.format(DateTimeFormatter.ofPattern("d MMM, HH:mm", Russian))
    }
}.getOrDefault("Время не указано")

@Composable
private fun CardHeading(glyph: DashboardGlyph, title: String) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        DashboardIcon(glyph, Muted, 20.dp)
        Text(title, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, lineHeight = 18.sp)
    }
}

@Composable
private fun ShortcutCard(
    title: String,
    subtitle: String,
    glyph: DashboardGlyph,
    stacked: Boolean,
    onClick: () -> Unit,
    modifier: Modifier
) {
    Column(
        modifier.heightIn(min = 94.dp).clip(CardShape).background(Glass)
            .border(1.dp, Color.White, CardShape).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 11.dp)
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(ShortcutIconGap),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(ShortcutBadgeSize).background(Badge, CircleShape), contentAlignment = Alignment.Center) {
                DashboardIcon(glyph, Blue, 27.dp)
            }
            if (stacked) {
                Spacer(Modifier.weight(1f))
            } else {
                ShortcutTitle(title, Modifier.weight(1f))
            }
            Box(Modifier.size(22.dp).background(Page, CircleShape), contentAlignment = Alignment.Center) {
                DashboardIcon(DashboardGlyph.Arrow, Ink, 16.dp)
            }
        }
        Column(Modifier.padding(start = if (stacked) 0.dp else ShortcutBadgeSize + ShortcutIconGap, top = 4.dp)) {
            if (stacked) {
                ShortcutTitle(title.replace('\n', ' '))
                Spacer(Modifier.height(3.dp))
            }
            Text(subtitle, fontSize = 11.sp, lineHeight = 14.sp, color = Muted)
        }
    }
}

@Composable
private fun ShortcutTitle(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
        lineHeight = 16.sp, letterSpacing = 0.sp, color = Ink)
}

internal enum class DashboardTab { HOME, HISTORY, GARAGE }

@Composable
internal fun DashboardNavigation(selected: DashboardTab, onHome: () -> Unit, onOpenSessions: () -> Unit, onOpenCars: () -> Unit, onMore: () -> Unit) {
    Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 11.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center) {
        Row(
            Modifier.widthIn(max = 542.dp).fillMaxWidth().shadow(8.dp, CircleShape, ambientColor = Blue, spotColor = Blue)
                .clip(CircleShape).background(Color.White.copy(alpha = 0.93f)).padding(5.dp).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            NavTab("Главная", DashboardGlyph.Home, Modifier.weight(1f), selected == DashboardTab.HOME, onHome)
            NavTab("История", DashboardGlyph.Clock, Modifier.weight(1f), selected == DashboardTab.HISTORY, onOpenSessions)
            NavTab("Автомобиль", DashboardGlyph.Car, Modifier.weight(1f), selected == DashboardTab.GARAGE, onOpenCars)
            NavTab("Ещё", DashboardGlyph.Grid, Modifier.weight(1f), false, onMore)
        }
    }
}

@Composable
private fun NavTab(label: String, glyph: DashboardGlyph, modifier: Modifier, selected: Boolean, onClick: () -> Unit) {
    val tint = if (selected) Color.White else Muted
    Column(
        modifier.heightIn(min = 52.dp).clip(CircleShape)
            .then(if (selected) Modifier.background(Night) else Modifier)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick).padding(vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically)
    ) {
        DashboardIcon(glyph, tint, 22.dp)
        Text(label, fontSize = 11.sp, lineHeight = 13.sp, color = tint,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
    }
}
