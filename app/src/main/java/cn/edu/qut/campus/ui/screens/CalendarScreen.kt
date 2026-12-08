package cn.edu.qut.campus.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cn.edu.qut.campus.R
import cn.edu.qut.campus.data.error.toAppError
import cn.edu.qut.campus.data.local.AppPreferences
import cn.edu.qut.campus.data.repository.ScheduleRepository
import cn.edu.qut.campus.service.CalendarSyncManager
import cn.edu.qut.campus.ui.components.text
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private enum class CalendarAction { SYNC, CLEAR }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CalendarScreen(
    repository: ScheduleRepository,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val syncManager = remember { CalendarSyncManager(context.applicationContext) }
    val prefs = repository.prefs
    val snackbarHostState = remember { SnackbarHostState() }

    BackHandler(enabled = true) { onBack() }

    var selectedReminderMinutes by remember { mutableIntStateOf(prefs.calendarReminderMinutes) }
    var isSyncing by remember { mutableStateOf(false) }
    var pendingAction by remember { mutableStateOf<CalendarAction?>(null) }

    val campus by prefs.campusFlow.collectAsStateWithLifecycle()

    fun openAppSettings() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        )
        runCatching { context.startActivity(intent) }
    }

    fun applyReminderMinutes(minutes: Int) {
        selectedReminderMinutes = minutes
        prefs.calendarReminderMinutes = minutes
    }

    fun performCalendarSync() {
        if (isSyncing) return
        scope.launch {
            isSyncing = true
            try {
                val courses = repository.coursesFlow.first()
                val minutes = prefs.calendarReminderMinutes
                val result = syncManager.syncCoursesToCalendar(
                    courses = courses,
                    termStartDate = prefs.termStartDate,
                    reminderMinutes = minutes,
                    campus = campus
                )
                if (result.isSuccess) {
                    val count = result.getOrNull() ?: 0
                    val msg = if (minutes > 0) {
                        context.getString(R.string.calendar_sync_success, count, campus, minutes)
                    } else {
                        context.getString(R.string.calendar_sync_success_no_reminder, count, campus)
                    }
                    snackbarHostState.showSnackbar(msg)
                } else {
                    snackbarHostState.showSnackbar(
                        context.getString(
                            R.string.common_sync_failed,
                            result.exceptionOrNull().toAppError().text(context)
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                snackbarHostState.showSnackbar(
                    context.getString(R.string.common_sync_failed, e.toAppError().text(context))
                )
            } finally {
                isSyncing = false
            }
        }
    }

    fun performCalendarClear() {
        if (isSyncing) return
        scope.launch {
            isSyncing = true
            try {
                val cleared = syncManager.clearCalendar()
                if (cleared) {
                    snackbarHostState.showSnackbar(context.getString(R.string.calendar_clear_success))
                } else {
                    snackbarHostState.showSnackbar(context.getString(R.string.calendar_clear_failed_generic))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                snackbarHostState.showSnackbar(
                    context.getString(R.string.calendar_clear_failed, e.toAppError().text(context))
                )
            } finally {
                isSyncing = false
            }
        }
    }

    val calendarPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val actionToRun = pendingAction
        pendingAction = null
        val granted = permissions[Manifest.permission.READ_CALENDAR] == true &&
            permissions[Manifest.permission.WRITE_CALENDAR] == true
        if (granted) {
            when (actionToRun) {
                CalendarAction.SYNC -> performCalendarSync()
                CalendarAction.CLEAR -> performCalendarClear()
                null -> Unit
            }
        } else {
            scope.launch {
                val action = snackbarHostState.showSnackbar(
                    message = context.getString(R.string.calendar_permission_denied),
                    actionLabel = context.getString(R.string.calendar_go_settings),
                    withDismissAction = true,
                    duration = SnackbarDuration.Long
                )
                if (action == SnackbarResult.ActionPerformed) {
                    openAppSettings()
                }
            }
        }
    }

    fun runWithCalendarPermission(action: CalendarAction) {
        val readCheck = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR)
        val writeCheck = ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR)
        if (readCheck == PackageManager.PERMISSION_GRANTED && writeCheck == PackageManager.PERMISSION_GRANTED) {
            when (action) {
                CalendarAction.SYNC -> performCalendarSync()
                CalendarAction.CLEAR -> performCalendarClear()
            }
        } else {
            pendingAction = action
            calendarPermissionLauncher.launch(
                arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
            )
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.calendar_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.common_back)
                        )
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(16.dp)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.CalendarMonth,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(36.dp)
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = stringResource(R.string.calendar_hero_title),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = stringResource(R.string.calendar_hero_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 20.sp
            )

            Spacer(modifier = Modifier.height(24.dp))

            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(modifier = Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Security,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = stringResource(R.string.calendar_isolation_hint, campus),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(28.dp))

            Text(
                text = stringResource(R.string.calendar_reminder_label),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(12.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                AppPreferences.REMINDER_OPTIONS.forEach { min ->
                    FilterChip(
                        selected = selectedReminderMinutes == min,
                        onClick = { applyReminderMinutes(min) },
                        label = {
                            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Text(stringResource(R.string.common_minutes_count, min), fontSize = 11.sp, maxLines = 1)
                            }
                        },
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Spacer(modifier = Modifier.height(36.dp))

            Button(
                onClick = { runWithCalendarPermission(CalendarAction.SYNC) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(12.dp),
                enabled = !isSyncing
            ) {
                if (isSyncing) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), color = MaterialTheme.colorScheme.onPrimary)
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(stringResource(R.string.calendar_syncing))
                } else {
                    Icon(Icons.Default.Sync, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(stringResource(R.string.calendar_sync_button))
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            OutlinedButton(
                onClick = { runWithCalendarPermission(CalendarAction.CLEAR) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
                shape = RoundedCornerShape(12.dp),
                enabled = !isSyncing
            ) {
                Text(stringResource(R.string.calendar_clear_button))
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}
