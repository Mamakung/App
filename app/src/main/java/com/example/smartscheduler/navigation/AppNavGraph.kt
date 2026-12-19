package com.example.smartscheduler.navigation

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import com.example.smartscheduler.ui.theme.AppTheme
import com.example.smartscheduler.update.UpdateHost
import com.example.smartscheduler.importer.ImportScreen
import com.example.smartscheduler.update.rememberAppUpdateViewModel
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.hilt.navigation.compose.hiltViewModel
import com.example.smartscheduler.ui.components.CategoryViewModel
import com.example.smartscheduler.ui.components.LocalCategories
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.smartscheduler.ui.screens.auth.LoginRegisterScreen
import com.example.smartscheduler.ui.screens.dashboard.DashboardScreen
import com.example.smartscheduler.ui.screens.schedule.BatchAssignScreen
import com.example.smartscheduler.ui.screens.schedule.RoutineScreen
import com.example.smartscheduler.ui.screens.settings.SettingsScreen

object Routes {
    const val AUTH = "auth"
    const val DASHBOARD = "dashboard"
    const val ROUTINE = "routine"
    const val BATCH_ASSIGN = "batch_assign"
    /** เปิดหน้าเพิ่มหลายวันพร้อมช่วงวันที่ (จากการลากเลือกในปฏิทิน) */
    const val BATCH_ASSIGN_RANGE = "batch_assign?from={from}&to={to}"
    fun batchAssignRange(from: java.time.LocalDate, to: java.time.LocalDate) = "batch_assign?from=$from&to=$to"
    const val IMPORT = "import"
    const val SETTINGS = "settings"
    const val SETTINGS_APPEARANCE = "settings/appearance"
    const val SETTINGS_CATEGORIES = "settings/categories"
    const val SETTINGS_ALERTS = "settings/alerts"
    const val SETTINGS_BACKUP = "settings/backup"
    const val NOTES = "notes"
    const val NOTES_FOLDER = "notes/folder/{id}"
    fun notesFolder(id: Long) = "notes/folder/$id"
    const val NOTE = "notes/note/{id}?folder={folder}"
    const val PDF = "notes/pdf/{id}"
    fun pdf(id: Long) = "notes/pdf/$id"
    fun note(id: Long, folder: Long? = null) = "notes/note/$id?folder=${folder ?: -1}"
}

private data class TabItem(val route: String, val label: String, val icon: ImageVector)

private val tabs = listOf(
    TabItem(Routes.DASHBOARD, "ปฏิทิน", Icons.Filled.CalendarMonth),
    TabItem(Routes.ROUTINE, "กิจวัตร", Icons.Filled.Repeat),
    TabItem(Routes.NOTES, "สมุด", Icons.Filled.EditNote),
    TabItem(Routes.SETTINGS, "ตั้งค่า", Icons.Filled.Settings)
)

@Composable
fun AppNavGraph(startDestination: String = Routes.AUTH, openUpdateOnStart: Boolean = false, openBackupOnStart: Boolean = false) {
    val navController: NavHostController = rememberNavController()
    // แตะแจ้งเตือน "ถึงเวลาสำรองข้อมูล" → เปิดหน้าสำรอง
    LaunchedEffect(openBackupOnStart) {
        if (openBackupOnStart && startDestination != Routes.AUTH) {
            kotlinx.coroutines.delay(300)
            runCatching { navController.navigate(Routes.SETTINGS_BACKUP) }
        }
    }
    // แตะวิดเจ็ต → ไปแท็บปฏิทิน (หน้าปฏิทินเปิดหน้าเดือนเอง) แม้ค้างอยู่หน้าอื่น
    val openDate by com.example.smartscheduler.widget.OpenDateRequest.date.collectAsState()
    LaunchedEffect(openDate) {
        if (openDate != null && startDestination != Routes.AUTH &&
            navController.currentBackStackEntry?.destination?.route != Routes.DASHBOARD
        ) {
            runCatching {
                navController.navigate(Routes.DASHBOARD) {
                    popUpTo(navController.graph.findStartDestination().id) { inclusive = false }
                    launchSingleTop = true
                }
            }
        }
    }
    val updateViewModel = rememberAppUpdateViewModel()
    if (com.example.smartscheduler.BuildConfig.SELF_UPDATE) UpdateHost(updateViewModel, openedFromNotification = openUpdateOnStart)
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val categoryViewModel: CategoryViewModel = hiltViewModel()
    val categories by categoryViewModel.categories.collectAsState()
    val categoryMap = remember(categories) { categories.associateBy { it.categoryId } }

    // หมวดหมู่ที่สร้างเอง ใช้หาสี/ไอคอน/ชื่อของกิจกรรมทุกหน้า
    val settingsViewModel: com.example.smartscheduler.ui.screens.settings.SettingsViewModel = hiltViewModel()
    val dragColor by settingsViewModel.dragColor.collectAsState()
    val motion by settingsViewModel.motion.collectAsState()
    val dark = com.example.smartscheduler.ui.theme.AppTheme.colors.dark
    val appearance = remember(dragColor, motion, dark) {
        val color = if (dragColor == com.example.smartscheduler.settings.AppSettings.DRAG_WHITE) androidx.compose.ui.graphics.Color(0xFFE6EEEA)
        else com.example.smartscheduler.ui.theme.TaskPalette.resolve(dragColor, dark)?.first ?: androidx.compose.ui.graphics.Color(0xFFE6EEEA)
        com.example.smartscheduler.settings.Appearance(color, motion)
    }

    CompositionLocalProvider(
        LocalCategories provides categoryMap,
        com.example.smartscheduler.settings.LocalAppearance provides appearance
    ) {
    Scaffold(
        bottomBar = {
            if (tabs.any { it.route == currentRoute }) {
                NavigationBar(containerColor = AppTheme.colors.surface, tonalElevation = 0.dp) {
                    tabs.forEach { tab ->
                        NavigationBarItem(
                            selected = currentRoute == tab.route,
                            onClick = {
                                navController.navigate(tab.route) {
                                    popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label) },
                            colors = NavigationBarItemDefaults.colors(
                                indicatorColor = AppTheme.colors.ink,
                                selectedIconColor = AppTheme.colors.ground,
                                selectedTextColor = AppTheme.colors.ink,
                                unselectedIconColor = AppTheme.colors.muted,
                                unselectedTextColor = AppTheme.colors.muted
                            )
                        )
                    }
                }
            }
        }
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = startDestination,
            modifier = Modifier.padding(padding)
        ) {
            composable(Routes.AUTH) {
                LoginRegisterScreen(
                    onAuthenticated = {
                        navController.navigate(Routes.DASHBOARD) { popUpTo(Routes.AUTH) { inclusive = true } }
                    }
                )
            }
            composable(Routes.DASHBOARD) {
                DashboardScreen(
                    onOpenBatchAssign = { navController.navigate(Routes.BATCH_ASSIGN) },
                    onOpenBatchRange = { a, b -> navController.navigate(Routes.batchAssignRange(a, b)) },
                    onOpenImport = { navController.navigate(Routes.IMPORT) }
                )
            }
            composable(Routes.ROUTINE) {
                RoutineScreen(
                    onOpenBatchAssign = { navController.navigate(Routes.BATCH_ASSIGN) },
                    onOpenImport = { navController.navigate(Routes.IMPORT) }
                )
            }
            // ---------- สมุด ----------
            composable(Routes.NOTES) {
                com.example.smartscheduler.ui.screens.notes.NotebookScreen(
                    onOpenFolder = { navController.navigate(Routes.notesFolder(it)) },
                    onOpenNote = { navController.navigate(Routes.note(it)) },
                    onOpenPdf = { navController.navigate(Routes.pdf(it)) },
                    onNewNote = { navController.navigate(Routes.note(-1, it)) }
                )
            }
            composable(Routes.NOTES_FOLDER, arguments = listOf(navArgument("id") { type = NavType.LongType })) {
                com.example.smartscheduler.ui.screens.notes.NotebookScreen(
                    onOpenFolder = { navController.navigate(Routes.notesFolder(it)) },
                    onOpenNote = { navController.navigate(Routes.note(it)) },
                    onOpenPdf = { navController.navigate(Routes.pdf(it)) },
                    onNewNote = { navController.navigate(Routes.note(-1, it)) },
                    onBack = { navController.popBackStack() }
                )
            }
            composable(
                Routes.NOTE,
                arguments = listOf(
                    navArgument("id") { type = NavType.LongType },
                    navArgument("folder") { type = NavType.LongType; defaultValue = -1L }
                )
            ) {
                com.example.smartscheduler.ui.screens.notes.NoteEditorScreen(onBack = { navController.popBackStack() })
            }
            composable(Routes.PDF, arguments = listOf(navArgument("id") { type = NavType.LongType })) {
                com.example.smartscheduler.ui.screens.notes.PdfReaderScreen(onBack = { navController.popBackStack() })
            }
            composable(Routes.IMPORT) {
                ImportScreen(
                    onBack = { navController.popBackStack() },
                    onDone = {
                        navController.navigate(Routes.DASHBOARD) {
                            popUpTo(navController.graph.findStartDestination().id) { inclusive = false }
                            launchSingleTop = true
                        }
                    }
                )
            }
            composable(Routes.BATCH_ASSIGN) {
                BatchAssignScreen(onBack = { navController.popBackStack() })
            }
            composable(
                Routes.BATCH_ASSIGN_RANGE,
                arguments = listOf(
                    navArgument("from") { type = NavType.StringType; nullable = true; defaultValue = null },
                    navArgument("to") { type = NavType.StringType; nullable = true; defaultValue = null }
                )
            ) {
                BatchAssignScreen(onBack = { navController.popBackStack() })
            }
            composable(Routes.SETTINGS) {
                SettingsScreen(
                    onOpenAppearance = { navController.navigate(Routes.SETTINGS_APPEARANCE) },
                    onOpenAlerts = { navController.navigate(Routes.SETTINGS_ALERTS) },
                    onOpenCategories = { navController.navigate(Routes.SETTINGS_CATEGORIES) },
                    onOpenBackup = { navController.navigate(Routes.SETTINGS_BACKUP) }
                )
            }
            composable(Routes.SETTINGS_APPEARANCE) {
                com.example.smartscheduler.ui.screens.settings.AppearanceScreen(onBack = { navController.popBackStack() })
            }
            composable(Routes.SETTINGS_ALERTS) {
                com.example.smartscheduler.ui.screens.settings.AlertsScreen(onBack = { navController.popBackStack() })
            }
            composable(Routes.SETTINGS_BACKUP) {
                com.example.smartscheduler.ui.screens.settings.BackupScreen(onBack = { navController.popBackStack() })
            }
            composable(Routes.SETTINGS_CATEGORIES) {
                com.example.smartscheduler.ui.screens.settings.CategoriesScreen(onBack = { navController.popBackStack() })
            }
        }
    }
    }
}
