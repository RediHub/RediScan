package com.redisense.rediscan.app

import android.Manifest
import android.content.Context
import android.content.ClipData
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import com.redisense.rediscan.core.ui.LocalFloatingBarBottomPadding
import com.redisense.rediscan.core.ui.RsSineInOut80
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import com.redisense.rediscan.core.ui.RsTokens
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.IntentCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.redisense.rediscan.app.onboarding.OnboardingScreen
import com.redisense.rediscan.app.ui.theme.RediScanTheme
import com.redisense.rediscan.core.ui.FrostedBackdropHost
import com.redisense.rediscan.feature.library.BottomTabPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.navigation.NavBackStackEntry
import com.redisense.rediscan.core.data.ImageImportBannerSnapshot
import com.redisense.rediscan.core.data.ImageImportTracker
import com.redisense.rediscan.core.data.ImportProgressTracker
import com.redisense.rediscan.core.data.OnboardingPrefs
import com.redisense.rediscan.core.data.CaptureSettingsPrefs
import com.redisense.rediscan.core.data.ProgressNotifications
import com.redisense.rediscan.core.storage.copyOwnedCacheFile
import com.redisense.rediscan.core.storage.deleteOwnedCacheFiles
import com.redisense.rediscan.feature.capture.CameraController
import com.redisense.rediscan.feature.capture.CaptureEvent
import com.redisense.rediscan.feature.capture.CaptureReviewHost
import com.redisense.rediscan.feature.capture.CaptureReviewScreen
import com.redisense.rediscan.feature.capture.CaptureScreen
import com.redisense.rediscan.feature.capture.CaptureScreenState
import com.redisense.rediscan.feature.capture.CaptureViewModel
import com.redisense.rediscan.feature.capture.CornerModel
import com.redisense.rediscan.feature.capture.ImageImportSessionManager
import com.redisense.rediscan.feature.capture.ImportedImageReviewScreen
import com.redisense.rediscan.feature.export.ExportScreen
import com.redisense.rediscan.feature.export.ImageExportScreen
import com.redisense.rediscan.feature.export.pruneStaleExports
import com.redisense.rediscan.feature.library.BottomNavBar
import com.redisense.rediscan.feature.library.BottomNavTab
import com.redisense.rediscan.feature.library.DevicesScreen
import com.redisense.rediscan.feature.library.DocumentDetailScreen
import com.redisense.rediscan.feature.library.ImportDestinationScreen
import com.redisense.rediscan.feature.library.ImportScreen
import com.redisense.rediscan.feature.library.LibraryScreen
import com.redisense.rediscan.feature.library.RecentsScreen
import com.redisense.rediscan.feature.library.SignatureDrawScreen
import com.redisense.rediscan.feature.library.SignatureLibraryScreen
import com.redisense.rediscan.feature.library.CameraCompatibilityScreen
import com.redisense.rediscan.feature.library.LogsScreen
import com.redisense.rediscan.feature.library.AppVersionInfo
import com.redisense.rediscan.feature.library.SettingsScreen
import com.redisense.rediscan.feature.library.SignaturePlacementScreen
import com.redisense.rediscan.feature.library.TrashScreen
import com.redisense.rediscan.feature.library.formatSize
import com.redisense.rediscan.feature.capture.performCaptureCompletedHaptic
import androidx.navigation.NavController
import androidx.navigation.NavDestination
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import com.redisense.rediscan.feature.search.SearchScreen
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    // Share-sheet entry point (SPEC item 4) — a plain Activity-scoped flow, not a ViewModel: this
    // is transient one-shot intent data, not state that should survive process death/recreation.
    private val pendingImportUris = MutableStateFlow<List<Uri>?>(null)

    // Drives the "Copying files…" overlay while handleIncomingIntent's cache copy is in flight —
    // null means no copy running. Same Activity-scoped-not-ViewModel reasoning as pendingImportUris.
    private val copyProgress = MutableStateFlow<CopyProgress?>(null)
    private val pendingReviewImport = MutableStateFlow<ImageImportBannerSnapshot.Ready?>(null)

    @Inject lateinit var onboardingPrefs: OnboardingPrefs
    @Inject lateinit var cornerModel: CornerModel
    @Inject lateinit var cameraController: CameraController
    @Inject lateinit var captureSettingsPrefs: CaptureSettingsPrefs
    @Inject lateinit var imageImportSessionManager: ImageImportSessionManager
    @Inject lateinit var imageImportTracker: ImageImportTracker
    @Inject lateinit var importProgressTracker: ImportProgressTracker

    // Import/OCR/capture progress notifications — must be registered before STARTED, so this is
    // a field initializer, not something called lazily from inside onCreate's body.
    private val notificationPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Android 15+ (targetSdk 35+, which this app is) forces edge-to-edge regardless of
        // whether the app opts in — without this call the framework never configures
        // decorFitsSystemWindows/insets dispatch for it, so on some OEM skins (confirmed:
        // Samsung 3-button nav bar) Compose content draws full-bleed behind the nav bar instead
        // of Scaffold/NavigationBar's default WindowInsets padding reserving space for it.
        enableEdgeToEdge(
            statusBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = androidx.activity.SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.rgb(20, 21, 24)))
        activityScope.launch {
            pruneStaleExports(File(cacheDir, "exports"))
            pruneStaleAppCache(cacheDir, codeCacheDir = codeCacheDir)
            launch(kotlinx.coroutines.Dispatchers.IO) {
                cameraController.prewarmMetadata()
                captureSettingsPrefs.getFlashModeName()
                captureSettingsPrefs.getCaptureResolutionSize()
            }
            kotlinx.coroutines.delay(400)
            cornerModel.preloadLive(skipIfLiveCameraActive = true)
            kotlinx.coroutines.delay(800)
            cornerModel.preloadStill(skipIfLiveCameraActive = true)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        handleIncomingIntent(intent)
        // Read once at cold start, not observed reactively — Onboarding itself navigates away
        // (popUpTo the graph root) the moment it completes, so the start destination never needs
        // to change out from under an already-running NavHost.
        val startDestination: AppRoute = if (onboardingPrefs.isCompleted()) AppRoute.Library() else AppRoute.Onboarding
        setContent {
            RediScanTheme {
                FrostedBackdropHost {
                    RediScanNavHost(
                        pendingImportUris = pendingImportUris,
                        pendingReviewImport = pendingReviewImport,
                        copyProgress = copyProgress,
                        startDestination = startDestination,
                        imageImportSessionManager = imageImportSessionManager,
                        importProgressTracker = importProgressTracker,
                        onPrewarmCapture = { cameraController.prewarmOpen() },
                    )
                }
            }
        }
    }

    // launchMode="singleTop" — a share while the app is already running lands here instead of a
    // fresh onCreate.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        intent ?: return
        if (intent.action == ProgressNotifications.ACTION_REVIEW_PREPARED_IMPORT) {
            val ready = imageImportTracker.state.value as? ImageImportBannerSnapshot.Ready
            val requestedSessionId = intent.getStringExtra(ProgressNotifications.EXTRA_IMPORT_SESSION_ID)
            if (ready != null && (requestedSessionId == null || ready.sessionId == requestedSessionId)) {
                pendingReviewImport.value = ready
            }
            ProgressNotifications.cancelImportReadyForReview(applicationContext)
            return
        }
        val rawUris: List<Uri> = when (intent.action) {
            Intent.ACTION_SEND ->
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let(::listOf) ?: emptyList()
            Intent.ACTION_SEND_MULTIPLE ->
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) ?: emptyList()
            // "Open with RediScan" from a file manager — the Uri is intent.data, not EXTRA_STREAM.
            Intent.ACTION_VIEW -> intent.data?.let(::listOf) ?: emptyList()
            else -> emptyList()
        }
        val uris = rawUris.filter { uri ->
            val allowed = uri.scheme.equals("content", ignoreCase = true)
            if (!allowed) {
                Log.w("MainActivity", "Dropping incoming intent URI with disallowed scheme: ${uri.scheme}")
            }
            allowed
        }.take(MAX_SHARED_IMPORT_URIS)
        if (uris.isEmpty()) return
        // A share-sheet content:// grant is scoped to this Intent delivery and dies once the app
        // backgrounds/gets killed — many senders' providers (confirmed via logcat: WhatsApp's
        // MediaProvider, "Permission Denial: ... not exported") don't support persistable grants
        // at all, so takePersistableUriPermission isn't an option here. Copy the bytes into
        // app-private storage NOW, while the grant is still valid — the background import worker
        // (which may run minutes/hours later) then reads our own file, never the original Uri.
        // Not tied to this Activity's lifecycleScope: the copy must survive even if the user
        // backgrounds/destroys the Activity mid-copy, same reasoning as PageProcessingQueue's
        // Application-scoped SupervisorJob.
        activityScope.launch {
            val totalBytes = uris.sumOf { querySize(applicationContext, it).coerceAtLeast(0L) }
            var doneBytes = 0L
            var lastPostAtMs = 0L
            copyProgress.value = CopyProgress(0, totalBytes, fileIndex = 0, fileCount = uris.size)
            val localUris = uris.mapIndexedNotNull { index, uri ->
                if (doneBytes >= MAX_SHARED_IMPORT_TOTAL_BYTES) {
                    Log.w("MainActivity", "Stopping shared import copy: total cap reached")
                    return@mapIndexedNotNull null
                }
                val remainingBudget = (MAX_SHARED_IMPORT_TOTAL_BYTES - doneBytes).coerceAtLeast(0L)
                val perFileCap = minOf(MAX_SHARED_IMPORT_FILE_BYTES, remainingBudget)
                copySharedUriToLocalFile(applicationContext, uri, maxBytes = perFileCap) { delta ->
                    doneBytes += delta
                    val now = System.currentTimeMillis()
                    if (now - lastPostAtMs >= 100) { // throttle — a 64KB-per-chunk callback fires far more often than the UI needs to redraw
                        lastPostAtMs = now
                        copyProgress.value = CopyProgress(doneBytes, totalBytes, fileIndex = index, fileCount = uris.size)
                    }
                }
            }
            copyProgress.value = null
            if (localUris.isNotEmpty()) pendingImportUris.value = localUris
        }
    }

    private companion object {
        private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}

/** "Copying files…" overlay state — [bytesTotal] <= 0 means unknown size (indeterminate bar); [fileIndex] is 0-based. */
private data class CopyProgress(val bytesDone: Long, val bytesTotal: Long, val fileIndex: Int, val fileCount: Int)

private fun isPdfImportUri(context: Context, value: String): Boolean {
    val uri = Uri.parse(value)
    return runCatching { context.contentResolver.getType(uri) }.getOrNull().equals("application/pdf", ignoreCase = true) ||
        uri.lastPathSegment?.endsWith(".pdf", ignoreCase = true) == true ||
        queryDisplayName(context, uri)?.endsWith(".pdf", ignoreCase = true) == true
}

/** Delete only share-sheet copies owned directly by our shared_imports cache root. */
private fun cleanupSharedImportUris(uris: List<String>, scope: CoroutineScope, context: Context) {
    val ownedCopies = uris.mapNotNull { value ->
        Uri.parse(value).takeIf { it.scheme == "file" }?.path?.let(::File)
    }
    if (ownedCopies.isEmpty()) return
    scope.launch(Dispatchers.IO) {
        deleteOwnedCacheFiles(File(context.cacheDir, "shared_imports"), ownedCopies)
    }
}

private const val MAX_SHARED_IMPORT_URIS = 200
private const val MAX_SHARED_IMPORT_FILE_BYTES = 100L * 1024 * 1024
private const val MAX_SHARED_IMPORT_TOTAL_BYTES = 500L * 1024 * 1024
private const val MAX_SHARED_DISPLAY_NAME_BYTES = 180

private fun capUtf8FileName(name: String, maxBytes: Int): String {
    if (name.toByteArray(Charsets.UTF_8).size <= maxBytes) return name
    val dot = name.lastIndexOf('.')
    val ext = if (dot > 0 && dot < name.length - 1) name.substring(dot) else ""
    val extBytes = ext.toByteArray(Charsets.UTF_8).size
    val base = if (extBytes in 1 until maxBytes) name.substring(0, dot) else name
    val allowedBaseBytes = if (extBytes in 1 until maxBytes) maxBytes - extBytes else maxBytes
    val raw = base.toByteArray(Charsets.UTF_8)
    var end = minOf(raw.size, allowedBaseBytes)
    while (end > 0 && (raw[end - 1].toInt() and 0xC0) == 0x80) end--
    if (end > 0 && (raw[end - 1].toInt() and 0xC0) == 0xC0) end--
    val trimmedBase = String(raw, 0, end.coerceAtLeast(0), Charsets.UTF_8)
    return if (extBytes in 1 until maxBytes) trimmedBase + ext else trimmedBase
}

/** Copies [uri]'s bytes into the app's cache dir, preserving its original name/extension (MediaImporter's PDF-vs-image detection relies on it) so the returned `file://` Uri stays readable indefinitely, independent of the source Uri's own grant lifetime. [onProgress] fires with each chunk's byte count (a delta, not a running total). */
private suspend fun copySharedUriToLocalFile(
    context: Context,
    uri: Uri,
    maxBytes: Long = MAX_SHARED_IMPORT_FILE_BYTES,
    onProgress: (bytesCopied: Long) -> Unit,
): Uri? = withContext(Dispatchers.IO) {
    val rawName = com.redisense.rediscan.core.storage.sanitize(
        queryDisplayName(context, uri) ?: "shared_${System.currentTimeMillis()}",
    )
    val name = capUtf8FileName(rawName, MAX_SHARED_DISPLAY_NAME_BYTES)
    val root = File(context.cacheDir, "shared_imports")
    try {
        val dest = copyOwnedCacheFile(
            root = root,
            destinationName = "${UUID.randomUUID()}_$name",
            input = context.contentResolver.openInputStream(uri),
            maxBytes = maxBytes,
            onProgress = onProgress,
        ) ?: return@withContext null
        Uri.fromFile(dest)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("MainActivity", "Failed to cache shared uri $uri", e)
        null
    }
}

private fun queryDisplayName(context: Context, uri: Uri): String? = queryColumn(context, uri, OpenableColumns.DISPLAY_NAME) { it.getString(0) }

private fun querySize(context: Context, uri: Uri): Long = queryColumn(context, uri, OpenableColumns.SIZE) { it.getLong(0) } ?: -1L

private fun <T> queryColumn(context: Context, uri: Uri, column: String, extract: (Cursor) -> T): T? = try {
    context.contentResolver.query(uri, arrayOf(column), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) extract(cursor) else null
    }
} catch (e: Exception) {
    null
}

/**
 * Bottom-nav tab switch — always resets to a clean root instance of [route] (no per-tab
 * saveState/restoreState scroll/folder-depth preservation; simplest correct behavior, not a
 * deliberate scope cut users are likely to notice or ask for back).
 */
private fun NavController.navigateToTab(route: AppRoute) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { inclusive = false }
        launchSingleTop = true
    }
}

private const val SCREEN_SLIDE_DURATION_MS = 260

/**
 * Returns the horizontal direction for a screen change: positive means the target enters from
 * the right and the current screen leaves to the left. Bottom-nav destinations use their visual
 * order; all other destinations use the supplied regular-navigation or Back default.
 */
private fun tabNavigationDirection(
    initial: NavDestination,
    target: NavDestination,
    defaultDirection: Int,
): Int {
    val initialIndex = bottomNavTabIndex(initial)
    val targetIndex = bottomNavTabIndex(target)
    return if (initialIndex != null && targetIndex != null && initialIndex != targetIndex) {
        if (targetIndex > initialIndex) 1 else -1
    } else {
        defaultDirection
    }
}

private fun bottomNavTabIndex(destination: NavDestination): Int? = when {
    destination.hasRoute<AppRoute.Library>() -> 0
    destination.hasRoute<AppRoute.Recents>() -> 1
    destination.hasRoute<AppRoute.Trash>() -> 2
    destination.hasRoute<AppRoute.Settings>() -> 3
    else -> null
}

private fun NavDestination.bottomNavTab(): BottomNavTab? = when (bottomNavTabIndex(this)) {
    0 -> BottomNavTab.LIBRARY
    1 -> BottomNavTab.RECENTS
    2 -> BottomNavTab.TRASH
    3 -> BottomNavTab.SETTINGS
    else -> null
}

@Composable
private fun RediScanNavHost(
    pendingImportUris: MutableStateFlow<List<Uri>?>,
    pendingReviewImport: MutableStateFlow<ImageImportBannerSnapshot.Ready?>,
    copyProgress: MutableStateFlow<CopyProgress?>,
    startDestination: AppRoute,
    imageImportSessionManager: ImageImportSessionManager,
    importProgressTracker: ImportProgressTracker,
    onPrewarmCapture: () -> Unit = {},
) {
    val navController = rememberNavController()
    val detailNavController = rememberNavController()
    val isExpanded = LocalConfiguration.current.screenWidthDp >= 600
    val navigationScope = rememberCoroutineScope()
    val applicationContext = LocalContext.current.applicationContext

    fun openDetail(route: AppRoute) {
        if (isExpanded) {
            detailNavController.navigate(route) {
                popUpTo(detailNavController.graph.findStartDestination().id) { inclusive = false }
            }
        } else {
            navController.navigate(route)
        }
    }

    val pending by pendingImportUris.collectAsStateWithLifecycle()
    LaunchedEffect(pending) {
        val uris = pending ?: return@LaunchedEffect
        pendingImportUris.value = null // one-shot — consumed once, must not re-fire on recomposition/back-nav
        navController.navigate(AppRoute.ImportDestination(uris = uris.map { it.toString() }, currentFolderId = null))
    }

    val pendingReview by pendingReviewImport.collectAsStateWithLifecycle()
    LaunchedEffect(pendingReview) {
        val ready = pendingReview ?: return@LaunchedEffect
        pendingReviewImport.value = null
        navController.navigate(
            AppRoute.ImportImageReview(
                uris = ready.uris,
                folderId = ready.folderId,
                destDocId = ready.destDocId,
                sessionId = ready.sessionId,
                pdfIndexes = ready.pdfIndexes,
                reviewPrepared = true,
            ),
        )
    }

    val progress by copyProgress.collectAsStateWithLifecycle()
    val currentEntry by navController.currentBackStackEntryAsState()
    // Each navigation entry owns its pager, including a Library folder entry. Keeping
    // this state inside that entry preserves its saveable UI and ViewModel arguments.
    val tabPagers = remember { mutableStateMapOf<String, PagerState>() }
    val activePager = currentEntry?.id?.let { tabPagers[it] }
    val activeTab = activePager?.let { BottomNavTab.entries[it.currentPage] }
        ?: currentEntry?.destination?.bottomNavTab()
    var librarySelectionMode by remember { mutableStateOf(false) }
    var librarySearchMode by remember { mutableStateOf(false) }
    var trashSelectionMode by remember { mutableStateOf(false) }
    val showBottomNav = activeTab != null &&
        !(activeTab == BottomNavTab.LIBRARY && (librarySelectionMode || librarySearchMode)) &&
        !(activeTab == BottomNavTab.TRASH && trashSelectionMode)

    val tabContent: @Composable (BottomNavTab, Boolean) -> Unit = { tab, isActive ->
        when (tab) {
            BottomNavTab.LIBRARY -> {
                LibraryScreen(
                    onNavigateToFolder = { folderId -> navController.navigate(AppRoute.Library(folderId = folderId)) },
                    onNavigateToFolderOrRoot = { folderId -> navController.navigate(AppRoute.Library(folderId = folderId)) },
                    onNavigateToDocument = { documentId -> openDetail(AppRoute.DocumentDetail(documentId)) },
                    onNavigateToCapture = { folderId ->
                        onPrewarmCapture()
                        navController.navigate(AppRoute.Capture(folderId = folderId))
                    },
                    onExportRequested = { documentIds -> navController.navigate(AppRoute.Export(documentIds = documentIds)) },
                    onNavigateToImport = { uris, folderId ->
                        navController.navigate(AppRoute.ImportDestination(uris = uris, currentFolderId = folderId))
                    },
                    onReviewPreparedImages = { ready ->
                        navController.navigate(
                            AppRoute.ImportImageReview(
                                uris = ready.uris,
                                folderId = ready.folderId,
                                destDocId = ready.destDocId,
                                sessionId = ready.sessionId,
                                pdfIndexes = ready.pdfIndexes,
                                reviewPrepared = true,
                            ),
                        )
                    },
                    onNavigateToSignatures = { openDetail(AppRoute.SignatureLibrary()) },
                    onSelectionModeChanged = { if (isActive) librarySelectionMode = it },
                    onSearchModeChanged = { if (isActive) librarySearchMode = it },
                    searchContent = { query, closeSearch ->
                        SearchScreen(
                            onNavigateBack = closeSearch,
                            onNavigateToDocument = { documentId -> openDetail(AppRoute.DocumentDetail(documentId)) },
                            onNavigateToPage = { documentId, pageId, searchQuery ->
                                openDetail(AppRoute.DocumentDetail(documentId, openPageId = pageId, openPageQuery = searchQuery))
                            },
                            onNavigateToFolder = { folderId ->
                                closeSearch()
                                navController.navigate(AppRoute.Library(folderId))
                            },
                            embedded = true,
                            queryOverride = query,
                        )
                    },
                )
            }
            BottomNavTab.RECENTS -> RecentsScreen(
                onNavigateToDocument = { openDetail(AppRoute.DocumentDetail(it)) },
            )
            BottomNavTab.TRASH -> TrashScreen(
                onSelectionModeChanged = { if (isActive) trashSelectionMode = it },
            )
            BottomNavTab.SETTINGS -> SettingsScreen(
                onNavigateToDevices = { openDetail(AppRoute.Devices) },
                onNavigateToCameraCompatibility = { openDetail(AppRoute.CameraCompatibility) },
                onNavigateToLogs = { openDetail(AppRoute.Logs) },
                versionInfo = AppVersionInfo(
                    versionName = BuildConfig.VERSION_NAME,
                    stillDetectorVersion = BuildConfig.STILL_DETECTOR_VERSION,
                    liveDetectorVersion = BuildConfig.LIVE_DETECTOR_VERSION,
                    uiVersion = BuildConfig.UI_VERSION,
                ),
            )
        }
    }

    val navBackdropLayer = rememberGraphicsLayer()
    var navLayerOrigin by remember { mutableStateOf(Offset.Zero) }
    var bottomNavOrigin by remember { mutableStateOf(Offset.Zero) }
    var lastActiveTab by remember { mutableStateOf(BottomNavTab.LIBRARY) }
    if (activeTab != null) lastActiveTab = activeTab

    val detailEntry by detailNavController.currentBackStackEntryAsState()
    val hasDetail = detailEntry?.destination?.hasRoute<AppRoute.EmptyDetail>() == false
    val twoPaneActive = isExpanded && activeTab != null
    BackHandler(enabled = twoPaneActive && hasDetail) {
        detailNavController.popBackStack()
    }

    val navBarBottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    var leftPaneFraction by rememberSaveable { mutableFloatStateOf(0.45f) }
    var isDraggingDivider by remember { mutableStateOf(false) }
    var rowWidthPx by remember { mutableStateOf(0) }
    Box(modifier = Modifier.fillMaxSize().background(RsTokens.OledBlack)) {
        Row(modifier = Modifier.fillMaxSize().onSizeChanged { rowWidthPx = it.width }) {
            Box(
                modifier = if (twoPaneActive) {
                    Modifier.weight(leftPaneFraction).fillMaxHeight()
                } else {
                    Modifier.fillMaxSize()
                },
            ) {
        CompositionLocalProvider(
            LocalFloatingBarBottomPadding provides navBarBottomInset,
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .onGloballyPositioned { navLayerOrigin = it.positionInRoot() }
                    .drawWithContent {
                        if (showBottomNav) {
                            navBackdropLayer.record { this@drawWithContent.drawContent() }
                            drawLayer(navBackdropLayer)
                        } else {
                            drawContent()
                        }
                    },
            ) {
                NavHost(
                    navController = navController,
                    startDestination = startDestination,
                    modifier = Modifier.fillMaxSize(),
        // Keep bottom-nav switches spatial: a tab to the right enters from the right, while a
        // tab to the left enters from the left. Other forward navigation keeps the conventional
        // right-to-left push; Back reverses it.
        enterTransition = {
            slideInHorizontally(tween(SCREEN_SLIDE_DURATION_MS)) { width ->
                tabNavigationDirection(initialState.destination, targetState.destination, defaultDirection = 1) * width
            }
        },
        exitTransition = {
            slideOutHorizontally(tween(SCREEN_SLIDE_DURATION_MS)) { width ->
                -tabNavigationDirection(initialState.destination, targetState.destination, defaultDirection = 1) * width
            }
        },
        popEnterTransition = {
            slideInHorizontally(tween(SCREEN_SLIDE_DURATION_MS)) { width ->
                tabNavigationDirection(initialState.destination, targetState.destination, defaultDirection = -1) * width
            }
        },
        popExitTransition = {
            slideOutHorizontally(tween(SCREEN_SLIDE_DURATION_MS)) { width ->
                -tabNavigationDirection(initialState.destination, targetState.destination, defaultDirection = -1) * width
            }
        },
    ) {
        composable<AppRoute.Onboarding> {
            OnboardingScreen(
                onFinished = {
                    navController.navigate(AppRoute.Library()) {
                        popUpTo(0) { inclusive = true }
                    }
                },
            )
        }
        composable<AppRoute.Library> { entry ->
            TabDestination(entry, BottomNavTab.LIBRARY, showBottomNav, navBarBottomInset + 84.dp, tabPagers, tabContent)
        }
        composable<AppRoute.ImportDestination> { entry ->
            val route = entry.toRoute<AppRoute.ImportDestination>()
            val importScope = rememberCoroutineScope()
            var resolvingImport by remember { mutableStateOf(false) }
            val hasImageInputs by androidx.compose.runtime.produceState(initialValue = false, route.uris) {
                value = withContext(Dispatchers.IO) {
                    route.uris.any { !isPdfImportUri(applicationContext, it) }
                }
            }
            ImportDestinationScreen(
                currentFolderId = route.currentFolderId,
                busy = resolvingImport,
                showCornerDetectionOption = hasImageInputs,
                onProceed = { folderId, destDocId, skipCornerDetection ->
                    if (!resolvingImport) {
                        resolvingImport = true
                        importScope.launch {
                            try {
                                val pdfIndexes = withContext(Dispatchers.IO) {
                                    route.uris.indices.filter { isPdfImportUri(applicationContext, route.uris[it]) }
                                        .map(Int::toString)
                                }
                                if (pdfIndexes.size < route.uris.size) {
                                    imageImportSessionManager.startPreparation(
                                        sessionId = UUID.randomUUID().toString(),
                                        uris = route.uris,
                                        folderId = folderId,
                                        destDocId = destDocId,
                                        pdfIndexes = pdfIndexes,
                                        skipCornerDetection = skipCornerDetection,
                                    )
                                } else {
                                    importProgressTracker.enqueue(
                                        uris = route.uris.map(Uri::parse),
                                        folderId = folderId,
                                        destDocId = destDocId,
                                    )
                                }
                                navController.popBackStack()
                            } catch (error: kotlinx.coroutines.CancellationException) {
                                throw error
                            } finally { resolvingImport = false }
                        }
                    }
                },
                onCancel = {
                    val ownedCopies = route.uris.mapNotNull { uriString ->
                        Uri.parse(uriString).takeIf { it.scheme == "file" }?.path?.let(::File)
                    }
                    navigationScope.launch(Dispatchers.IO) {
                        deleteOwnedCacheFiles(File(applicationContext.cacheDir, "shared_imports"), ownedCopies)
                    }
                    navController.popBackStack()
                },
            )
        }
        composable<AppRoute.Recents> { entry ->
            TabDestination(entry, BottomNavTab.RECENTS, showBottomNav, navBarBottomInset + 84.dp, tabPagers, tabContent)
        }
        composable<AppRoute.DocumentDetail> { entry ->
            val route = entry.toRoute<AppRoute.DocumentDetail>()
            DocumentDetailScreen(
                initialOpenPageId = route.openPageId,
                initialSearchQuery = route.openPageQuery,
                onNavigateBack = { navController.popBackStack() },
                onNavigateToDocument = { docId -> navController.navigate(AppRoute.DocumentDetail(docId)) },
                onNavigateToFolder = { folderId -> navController.navigate(AppRoute.Library(folderId = folderId)) },
                onNavigateToCapture = { documentId ->
                    onPrewarmCapture()
                    navController.navigate(AppRoute.Capture(documentId = documentId))
                },
                onExportRequested = { documentId, pageIds ->
                    navController.navigate(AppRoute.Export(documentIds = listOf(documentId), pageIds = pageIds))
                },
                onExportImageRequested = { pageIds, format ->
                    navController.navigate(AppRoute.ExportImage(pageIds = pageIds, format = format))
                },
                onAddSignature = { pageId -> navController.navigate(AppRoute.SignatureLibrary(pickerForPageId = pageId)) },
                onEditPlacement = { pageId, placementId ->
                    navController.navigate(AppRoute.SignaturePlacement(pageId = pageId, placementId = placementId))
                },
            )
        }
        composable<AppRoute.SignatureLibrary> { entry ->
            val route = entry.toRoute<AppRoute.SignatureLibrary>()
            SignatureLibraryScreen(
                onNavigateBack = { navController.popBackStack() },
                onNavigateToDraw = { navController.navigate(AppRoute.SignatureDraw(pickerForPageId = route.pickerForPageId)) },
                onPicked = route.pickerForPageId?.let { pageId ->
                    { signatureId: String ->
                        navController.navigate(AppRoute.SignaturePlacement(pageId = pageId, signatureId = signatureId)) {
                            popUpTo<AppRoute.DocumentDetail> { inclusive = false }
                        }
                    }
                },
            )
        }
        composable<AppRoute.SignatureDraw> { entry ->
            val route = entry.toRoute<AppRoute.SignatureDraw>()
            SignatureDrawScreen(
                onCancel = { navController.popBackStack() },
                onSaved = { signatureId ->
                    val pageId = route.pickerForPageId
                    if (pageId != null) {
                        navController.navigate(AppRoute.SignaturePlacement(pageId = pageId, signatureId = signatureId)) {
                            popUpTo<AppRoute.DocumentDetail> { inclusive = false }
                        }
                    } else {
                        navController.popBackStack()
                    }
                },
            )
        }
        composable<AppRoute.SignaturePlacement> {
            SignaturePlacementScreen(onDone = { navController.popBackStack() })
        }
        composable<AppRoute.Capture> { entry ->
            val route = entry.toRoute<AppRoute.Capture>()
            CaptureRoute(
                onDone = { navController.popBackStack() },
                onSavedDocument = { docId ->
                    if (route.documentId != null) {
                        navController.popBackStack()
                    } else {
                        navController.navigate(AppRoute.DocumentDetail(docId)) {
                            popUpTo<AppRoute.Capture> { inclusive = true }
                        }
                    }
                },
            )
        }
        composable<AppRoute.Export> {
            ExportScreen(onDone = { navController.popBackStack() })
        }
        composable<AppRoute.ExportImage> {
            ImageExportScreen(onDone = { navController.popBackStack() })
        }
        composable<AppRoute.Import> {
            ImportScreen(
                onImported = { docIds ->
                    navController.popBackStack()
                    if (docIds.size == 1) navController.navigate(AppRoute.DocumentDetail(docIds[0]))
                },
            )
        }
        composable<AppRoute.ImportImageReview> { entry ->
            val route = entry.toRoute<AppRoute.ImportImageReview>()
            ImportedImageReviewScreen(
                onCancel = {
                    imageImportSessionManager.discardSession(route.sessionId)
                    cleanupSharedImportUris(route.uris, navigationScope, applicationContext)
                    navController.popBackStack()
                },
                onNavigateBack = {
                    navController.popBackStack()
                },
                onSave = { reviewedUris, enhanceMode ->
                    val retained = reviewedUris.toSet()
                    val replacedSources = route.uris.filter { it !in retained }
                    cleanupSharedImportUris(replacedSources, navigationScope, applicationContext)
                    if (reviewedUris.isNotEmpty()) {
                        importProgressTracker.enqueue(
                            uris = reviewedUris.map(Uri::parse),
                            folderId = route.folderId,
                            destDocId = route.destDocId,
                            enhanceMode = enhanceMode,
                        )
                    }
                    navController.popBackStack()
                },
            )
        }
        composable<AppRoute.Search> {
            SearchScreen(
                onNavigateBack = { navController.popBackStack() },
                onNavigateToDocument = { documentId ->
                    navController.navigate(AppRoute.DocumentDetail(documentId))
                },
                onNavigateToPage = { documentId, pageId, query ->
                    navController.navigate(AppRoute.DocumentDetail(documentId, openPageId = pageId, openPageQuery = query))
                },
                onNavigateToFolder = { folderId ->
                    navController.navigate(AppRoute.Library(folderId))
                },
            )
        }
        composable<AppRoute.Trash> { entry ->
            TabDestination(entry, BottomNavTab.TRASH, showBottomNav, navBarBottomInset + 84.dp, tabPagers, tabContent)
        }
        composable<AppRoute.Devices> {
            DevicesScreen(onNavigateBack = { navController.popBackStack() })
        }
        composable<AppRoute.CameraCompatibility> {
            CameraCompatibilityScreen(onNavigateBack = { navController.popBackStack() })
        }
        composable<AppRoute.Logs> {
            LogsScreen(onNavigateBack = { navController.popBackStack() })
        }
        composable<AppRoute.Settings> { entry ->
            TabDestination(entry, BottomNavTab.SETTINGS, showBottomNav, navBarBottomInset + 84.dp, tabPagers, tabContent)
        }
    }
            }
        }
        androidx.compose.animation.AnimatedVisibility(
            visible = showBottomNav && activeTab != null,
            enter = slideInVertically(tween(260, easing = RsSineInOut80)) { it } + fadeIn(tween(200)),
            exit = slideOutVertically(tween(200, easing = RsSineInOut80)) { it } + fadeOut(tween(150)),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            val selectedTab = activeTab ?: lastActiveTab
            BottomNavBar(
                selected = selectedTab,
                onSelect = { tab ->
                    if (tab != selectedTab && activePager != null) {
                        navigationScope.launch { activePager.animateScrollToPage(tab.ordinal) }
                    } else if (tab != selectedTab) when (tab) {
                        BottomNavTab.LIBRARY -> navController.navigateToTab(AppRoute.Library())
                        BottomNavTab.RECENTS -> navController.navigateToTab(AppRoute.Recents)
                        BottomNavTab.TRASH -> navController.navigateToTab(AppRoute.Trash)
                        BottomNavTab.SETTINGS -> navController.navigateToTab(AppRoute.Settings)
                    }
                },
                backdropLayer = navBackdropLayer,
                offsetFromLayer = bottomNavOrigin - navLayerOrigin,
                modifier = Modifier.onGloballyPositioned { bottomNavOrigin = it.positionInRoot() },
            )
        }
            } // end left / main pane
            if (twoPaneActive) {
                Box(
                    modifier = Modifier
                        .width(16.dp)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .width(1.dp)
                            .fillMaxHeight()
                            .background(
                                if (isDraggingDivider) {
                                    RsTokens.PrimaryBlue.copy(alpha = 0.55f)
                                } else {
                                    Color(0xFF222226)
                                },
                            ),
                    )
                    Box(
                        modifier = Modifier
                            .width(24.dp)
                            .height(72.dp)
                            .align(Alignment.Center)
                            .pointerInput(rowWidthPx) {
                                detectHorizontalDragGestures(
                                    onDragStart = { isDraggingDivider = true },
                                    onDragEnd = { isDraggingDivider = false },
                                    onDragCancel = { isDraggingDivider = false },
                                ) { change, dragAmount ->
                                    change.consume()
                                    if (rowWidthPx > 0) {
                                        leftPaneFraction = (leftPaneFraction + dragAmount / rowWidthPx.toFloat())
                                            .coerceIn(0.45f, 0.55f)
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .width(4.dp)
                                .height(40.dp)
                                .clip(CircleShape)
                                .background(
                                    if (isDraggingDivider) RsTokens.PrimaryBlue else Color(0xFF5A5F6B),
                                ),
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .weight(1f - leftPaneFraction)
                        .fillMaxHeight()
                        .background(RsTokens.OledBlack),
                ) {
                    NavHost(
                        navController = detailNavController,
                        startDestination = AppRoute.EmptyDetail,
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        composable<AppRoute.EmptyDetail> {
                            Box(
                                modifier = Modifier.fillMaxSize().background(RsTokens.OledBlack),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "Select a document or setting",
                                    color = RsTokens.TextSecondary,
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                            }
                        }
                        composable<AppRoute.DocumentDetail> { entry ->
                            val route = entry.toRoute<AppRoute.DocumentDetail>()
                            DocumentDetailScreen(
                                initialOpenPageId = route.openPageId,
                                initialSearchQuery = route.openPageQuery,
                                isDualPane = true,
                                onNavigateBack = { detailNavController.popBackStack() },
                                onNavigateToDocument = { docId -> openDetail(AppRoute.DocumentDetail(docId)) },
                                onNavigateToFolder = { folderId -> navController.navigate(AppRoute.Library(folderId = folderId)) },
                                onNavigateToCapture = { documentId ->
                    onPrewarmCapture()
                    navController.navigate(AppRoute.Capture(documentId = documentId))
                },
                                onExportRequested = { documentId, pageIds ->
                                    navController.navigate(AppRoute.Export(documentIds = listOf(documentId), pageIds = pageIds))
                                },
                                onExportImageRequested = { pageIds, format ->
                                    navController.navigate(AppRoute.ExportImage(pageIds = pageIds, format = format))
                                },
                                onAddSignature = { pageId ->
                                    detailNavController.navigate(AppRoute.SignatureLibrary(pickerForPageId = pageId))
                                },
                                onEditPlacement = { pageId, placementId ->
                                    detailNavController.navigate(AppRoute.SignaturePlacement(pageId = pageId, placementId = placementId))
                                },
                            )
                        }
                        composable<AppRoute.SignatureLibrary> { entry ->
                            val route = entry.toRoute<AppRoute.SignatureLibrary>()
                            SignatureLibraryScreen(
                                onNavigateBack = { detailNavController.popBackStack() },
                                onNavigateToDraw = {
                                    detailNavController.navigate(AppRoute.SignatureDraw(pickerForPageId = route.pickerForPageId))
                                },
                                onPicked = route.pickerForPageId?.let { pageId ->
                                    { signatureId: String ->
                                        detailNavController.navigate(AppRoute.SignaturePlacement(pageId = pageId, signatureId = signatureId)) {
                                            popUpTo<AppRoute.DocumentDetail> { inclusive = false }
                                        }
                                    }
                                },
                            )
                        }
                        composable<AppRoute.SignatureDraw> { entry ->
                            val route = entry.toRoute<AppRoute.SignatureDraw>()
                            SignatureDrawScreen(
                                onCancel = { detailNavController.popBackStack() },
                                onSaved = { signatureId ->
                                    val pageId = route.pickerForPageId
                                    if (pageId != null) {
                                        detailNavController.navigate(AppRoute.SignaturePlacement(pageId = pageId, signatureId = signatureId)) {
                                            popUpTo<AppRoute.DocumentDetail> { inclusive = false }
                                        }
                                    } else {
                                        detailNavController.popBackStack()
                                    }
                                },
                            )
                        }
                        composable<AppRoute.SignaturePlacement> {
                            SignaturePlacementScreen(onDone = { detailNavController.popBackStack() })
                        }
                        composable<AppRoute.Devices> {
                            DevicesScreen(onNavigateBack = { detailNavController.popBackStack() })
                        }
                        composable<AppRoute.CameraCompatibility> {
                            CameraCompatibilityScreen(onNavigateBack = { detailNavController.popBackStack() })
                        }
                        composable<AppRoute.Logs> {
                            LogsScreen(onNavigateBack = { detailNavController.popBackStack() })
                        }
                    }
                }
            }
        }
    progress?.let { CopyProgressOverlay(it) }
    }
}

/** Pager state and screen ViewModels remain owned by the current navigation entry. */
@Composable
private fun TabDestination(
    entry: NavBackStackEntry,
    initialTab: BottomNavTab,
    swipeEnabled: Boolean,
    floatingBarBottomPadding: androidx.compose.ui.unit.Dp,
    pagers: MutableMap<String, PagerState>,
    content: @Composable (BottomNavTab, Boolean) -> Unit,
) {
    val state = rememberPagerState(initialPage = initialTab.ordinal) { BottomNavTab.entries.size }
    val scope = rememberCoroutineScope()
    DisposableEffect(entry.id, state) {
        pagers[entry.id] = state
        onDispose { pagers.remove(entry.id) }
    }
    // Back from a secondary tab returns to Library before leaving its folder/root.
    // A page's own search/selection Back handler takes precedence while active.
    BackHandler(enabled = state.currentPage != BottomNavTab.LIBRARY.ordinal) {
        scope.launch { state.animateScrollToPage(BottomNavTab.LIBRARY.ordinal) }
    }
    // Keep floating bottom-nav clearance constant for tab destinations so exiting to a detail
    // route (where showBottomNav flips false mid-transition) never clamps saved scroll state.
    CompositionLocalProvider(
        LocalFloatingBarBottomPadding provides floatingBarBottomPadding,
    ) {
        BottomTabPager(state, swipeEnabled, content = content)
    }
}

/** Full-screen scrim shown while [MainActivity]'s share-intent cache copy is in flight, so Library never visibly flashes underneath it before the "how to save" screen appears. */
@Composable
private fun CopyProgressOverlay(progress: CopyProgress) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.6f))
            .clickable(enabled = false) {}, // swallow taps through to whatever's underneath
        contentAlignment = Alignment.Center,
    ) {
        Card {
            Column(
                modifier = Modifier.padding(24.dp).widthIn(min = 220.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    if (progress.fileCount > 1) "Copying file ${progress.fileIndex + 1} of ${progress.fileCount}…" else "Copying file…",
                    style = MaterialTheme.typography.bodyLarge,
                )
                Spacer(Modifier.height(12.dp))
                if (progress.bytesTotal > 0) {
                    LinearProgressIndicator(
                        progress = { (progress.bytesDone.toFloat() / progress.bytesTotal).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "${formatSize(progress.bytesDone)} of ${formatSize(progress.bytesTotal)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

/**
 * Shared across [CaptureScreen] and [CaptureReviewScreen] — a 2-state flow
 * doesn't need its own nav destinations, [CaptureScreenState] hoisted here
 * is enough. [CaptureViewModel] is nav-arg-aware (documentId/folderId) via
 * `hiltViewModel()`'s automatic `SavedStateHandle` wiring inside this
 * `composable<AppRoute.Capture>` scope.
 */
@Composable
private fun CaptureRoute(
    onDone: () -> Unit,
    onSavedDocument: (String) -> Unit = { onDone() },
) {
    val viewModel: CaptureViewModel = hiltViewModel()
    val screenState by viewModel.screenState.collectAsState()
    val captureBusy by viewModel.captureBusy.collectAsStateWithLifecycle()
    val cameraMessage by viewModel.cameraMessage.collectAsStateWithLifecycle()
    val defaultEnhanceMode by viewModel.defaultEnhanceMode.collectAsStateWithLifecycle()
    val reviewAfterEachScan by viewModel.reviewAfterEachScan.collectAsStateWithLifecycle()
    val hostView = LocalView.current

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                // Error gets a proper sync-status-line/toast surface in a
                // later batch (SPEC.md §12) — per-page success is now
                // visible via the tray's TrayItem.status instead of a
                // separate Saved event.
                is CaptureEvent.Error -> Unit
                is CaptureEvent.Captured -> performCaptureCompletedHaptic(hostView)
                is CaptureEvent.Saved -> onSavedDocument(event.documentId)
                is CaptureEvent.OriginalReady -> {
                    val original = event.original
                    val context = hostView.context
                    if (original.savedToDownloads) Toast.makeText(context,
                        "Original saved in Downloads/RediScan/Originals", Toast.LENGTH_LONG).show()
                    try {
                        val share = Intent(Intent.ACTION_SEND).apply {
                            type = original.mimeType
                            putExtra(Intent.EXTRA_STREAM, original.uri)
                            clipData = ClipData.newUri(context.contentResolver, original.name, original.uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(share, "Share unfiltered original"))
                    } catch (e: Exception) {
                        Toast.makeText(context, "Could not open sharing: ${e.message.orEmpty()}", Toast.LENGTH_LONG).show()
                    }
                }
                is CaptureEvent.OriginalExportFailed -> Toast.makeText(hostView.context,
                    "Could not export original: ${event.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    // Hardware back from Review is pure navigation now — nothing is
    // discarded, it just returns to Camera (the Review screen keeps every
    // captured page until Save/Delete acts on it explicitly).
    BackHandler(enabled = screenState !is CaptureScreenState.Camera) {
        when (screenState) {
            is CaptureScreenState.Review -> viewModel.onReviewBackToCamera()
            is CaptureScreenState.Camera -> Unit
        }
    }

    CaptureReviewHost(
        cameraVisible = screenState is CaptureScreenState.Camera,
        captureBusy = captureBusy,
        camera = { presented -> CaptureScreen(viewModel = viewModel, onDone = onDone, presented = presented) },
        review = {
            val pages by viewModel.pendingPages.collectAsStateWithLifecycle()
            val activeIndex by viewModel.activeReviewIndex.collectAsStateWithLifecycle()
            val exportingOriginal by viewModel.exportingOriginal.collectAsStateWithLifecycle()
            val maskRevision by viewModel.maskRevision.collectAsStateWithLifecycle()
            CaptureReviewScreen(
                pages = pages,
                activeIndex = activeIndex,
                onSelectPage = viewModel::onReviewPageSelected,
                onQuadChanged = viewModel::updateActiveQuad,
                onCropModeChanged = viewModel::setCropMode,
                onSaveAll = viewModel::onSaveAllPressed,
                onDeleteActive = viewModel::onDeleteActivePressed,
                onRetakeActive = viewModel::onRetakeActivePressed,
                onRotateActive = viewModel::onRotateActivePressed,
                onRotateLeftActive = viewModel::onRotateLeftActivePressed,
                onSelectAllActive = viewModel::onSelectAllActivePressed,
                onRedetectActive = viewModel::onRedetectActivePressed,
                onBackToCamera = viewModel::onReviewBackToCamera,
                showBackAction = !reviewAfterEachScan,
                exportingOriginal = exportingOriginal,
                processing = captureBusy,
                processingMessage = cameraMessage,
                saveEnabled = !captureBusy,
                enhanceMode = defaultEnhanceMode,
                onEnhanceModeSelected = viewModel::setDefaultEnhanceMode,
                maskRevision = maskRevision,
            )
        },
    )
}
