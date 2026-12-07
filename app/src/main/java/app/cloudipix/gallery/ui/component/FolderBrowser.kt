package app.cloudipix.gallery.ui.component

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import app.cloudipix.gallery.R
import app.cloudipix.gallery.core.media.StorageRoot
import app.cloudipix.gallery.core.media.storageRoots
import app.cloudipix.gallery.core.model.validFolderName
import app.cloudipix.gallery.ui.theme.GalleryTheme
import app.cloudipix.gallery.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 모든 파일 접근 권한으로 기기 폴더를 둘러보고 하나를 고른다. 폴더 선택기와 달리 Download 루트도 고를 수 있다.
 * [excluded]와 그 하위 폴더는 목록에서 빼고 고를 수도 없다. 결과는 절대 경로다.
 */
@Composable
internal fun FolderBrowser(
    title: String,
    initialPath: String?,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
    excluded: String? = null,
    selectStorageRoot: Boolean = true,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val roots = remember(excluded) {
        context.storageRoots().filter { excluded == null || excluded.isWithin(it.path) }
    }
    var requestedPath by rememberSaveable {
        mutableStateOf(initialPath?.trimEnd('/')?.takeIf { path ->
            roots.any { path.isWithin(it.path) } && File(path).isDirectory
        })
    }
    var creating by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf<OpenedFolder?>(null) }
    // 읽어 둔 폴더 목록이다. 메인 스레드에서만 읽고 쓴다.
    val listings = remember(excluded) { HashMap<String, List<File>>() }
    fun isRoot(path: String) = roots.any { it.path == path }
    // 저장소 최상위의 위는 저장소 목록(null)이다.
    fun parentOf(path: String): String? {
        val root = roots.firstOrNull { path.isWithin(it.path) }
        return if (root == null || root.path == path) null else File(path).parent
    }
    fun browse(path: String?) {
        requestedPath = path
        // 읽어 둔 목록이 있으면 누른 즉시 바꾸고, 최신 목록은 뒤에서 다시 읽어 맞춘다.
        val cached = path?.let(listings::get)
        when {
            cached != null -> opened = OpenedFolder(path, cached)
            path == null -> opened = null
        }
    }
    val destination = requestedPath
    LaunchedEffect(destination) {
        if (destination == null) return@LaunchedEffect
        val result = listFolders(destination, isRoot(destination), excluded)
        if (requestedPath != destination) return@LaunchedEffect
        val folders = result.getOrNull()
        if (folders == null) {
            listings.remove(destination)
            // 읽어 둔 목록으로 이미 들어왔으면 위 폴더로 돌아가고, 아니면 보던 폴더에 머문다.
            if (opened?.path == destination) browse(parentOf(destination)) else requestedPath = opened?.path
            Toast.makeText(context, R.string.folder_browser_read_failed, Toast.LENGTH_SHORT).show()
            return@LaunchedEffect
        }
        listings[destination] = folders
        if (opened != OpenedFolder(destination, folders)) opened = OpenedFolder(destination, folders)
        // 다음에 누를 위 폴더와 하위 폴더의 목록을 미리 읽어 둔다. 다른 폴더로 옮기면 취소된다.
        val next = listOfNotNull(parentOf(destination)) + folders.take(MAX_PREFETCH_FOLDERS).map(File::getPath)
        for (folderPath in next) {
            if (folderPath in listings) continue
            listFolders(folderPath, isRoot(folderPath), excluded).getOrNull()?.let { listings[folderPath] = it }
        }
    }
    val path = opened?.path
    val root = path?.let { p -> roots.firstOrNull { p.isWithin(it.path) } }
    val folders = opened?.folders.orEmpty()
    val selectable = path != null && path == destination && (selectStorageRoot || path != root?.path) &&
        excluded?.let { path.isWithin(it) || it == File(path).parent } != true

    GallerySheet(title, onDismiss, skipPartiallyExpanded = true) {
        Text(
            path?.let { storagePathLabel(it) } ?: stringResource(R.string.sync_internal_storage),
            style = GalleryTheme.type.meta,
            color = GalleryTheme.colors.textMuted,
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = Spacing.screen).padding(bottom = 8.dp),
        )
        key(path) {
            LazyColumn(
                Modifier
                    .height((LocalConfiguration.current.screenHeightDp * 0.55f).dp)
                    .fillMaxWidth()
                    .nestedScroll(FolderListScrollConnection),
            ) {
                if (path == null) {
                    items(roots, key = StorageRoot::id) { storage ->
                        BrowserRow(storagePathLabel(storage.path), GalleryIcons.Folder) { browse(storage.path) }
                    }
                } else {
                    item {
                        BrowserRow(stringResource(R.string.folder_browser_up), GalleryIcons.Back) {
                            // 저장소 최상위에서는 저장소 목록으로 돌아간다.
                            browse(parentOf(path))
                        }
                    }
                    item {
                        BrowserRow(stringResource(R.string.files_new_folder), GalleryIcons.Add, path == destination) {
                            if (path == requestedPath) creating = true
                        }
                    }
                    if (folders.isEmpty()) item {
                        Text(
                            stringResource(R.string.folder_browser_empty),
                            style = GalleryTheme.type.meta,
                            color = GalleryTheme.colors.textFaint,
                            modifier = Modifier.padding(horizontal = Spacing.screen, vertical = 12.dp),
                        )
                    }
                    items(folders, key = File::getPath) { folder ->
                        BrowserRow(folder.name, GalleryIcons.Folder) { browse(folder.path) }
                    }
                }
            }
        }
        DialogButtons(
            enabled = selectable,
            onDismiss = onDismiss,
            onConfirm = { if (path == requestedPath) path?.let(onPick) },
            confirmLabel = stringResource(R.string.folder_browser_select),
            modifier = Modifier.padding(horizontal = Spacing.screen).padding(bottom = Spacing.base),
        )
    }

    if (creating && path != null) TextDialog(
        title = stringResource(R.string.files_new_folder),
        initial = "",
        isValid = { validFolderName(it.trim()) },
        onConfirm = { name ->
            creating = false
            val folder = File(path, name.trim())
            scope.launch {
                val created = withContext(Dispatchers.IO) { folder.mkdir() }
                if (created) {
                    // 새 폴더는 비어 있고, 위로 돌아왔을 때 부모 목록에도 바로 보이게 한다.
                    listings[folder.path] = emptyList()
                    listings[path]?.let { siblings -> listings[path] = (siblings + folder).sortedBy { it.name.lowercase() } }
                    if (requestedPath == path) browse(folder.path)
                } else Toast.makeText(context, R.string.folder_browser_create_failed, Toast.LENGTH_SHORT).show()
            }
        },
        onDismiss = { creating = false },
    )
}

private data class OpenedFolder(val path: String, val folders: List<File>)

// 한 폴더에서 미리 읽을 하위 폴더 수다. 목록 앞쪽, 화면 몇 장 분량까지만 읽는다.
private const val MAX_PREFETCH_FOLDERS = 40

// 목록이 맨 위에 닿은 뒤 남은 아래 방향 스크롤이 탐색창을 닫지 않도록 소비한다.
private object FolderListScrollConnection : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        Offset(0f, available.y.coerceAtLeast(0f))

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
        Velocity(0f, available.y.coerceAtLeast(0f))
}

private suspend fun listFolders(path: String, isRoot: Boolean, excluded: String?): Result<List<File>> = withContext(Dispatchers.IO) {
    runCatching {
        checkNotNull(File(path).listFiles())
            .filter { it.isDirectory && !it.name.startsWith('.') && !(isRoot && it.name == "Android") }
            .filterNot { folder -> excluded != null && folder.path.isWithin(excluded) }
            .sortedBy { it.name.lowercase() }
    }
}

private fun String.isWithin(parent: String): Boolean {
    val base = parent.trimEnd('/')
    return this == base || startsWith("$base/")
}

@Composable
private fun BrowserRow(title: String, icon: ImageVector, enabled: Boolean = true, onClick: () -> Unit) {
    val colors = GalleryTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = Spacing.screen),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, contentDescription = null, tint = colors.textMuted, modifier = Modifier.iconSize(20.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = GalleryTheme.type.body, color = colors.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
