package com.redisense.rediscan.app

import kotlinx.serialization.Serializable

/** Type-safe Navigation-Compose routes (3 real destinations replacing Batch 1-4's ad-hoc 2-state switch). */
sealed interface AppRoute {
    @Serializable
    data object Onboarding : AppRoute

    @Serializable
    data class Library(val folderId: String? = null) : AppRoute

    @Serializable
    data object Recents : AppRoute

    // openPageId, when set, opens straight into that page's full-screen viewer instead of the
    // grid (Search's per-page result rows — see MainActivity's DocumentDetail composable).
    // openPageQuery carries the search term along so the viewer can highlight where it matched.
    @Serializable
    data class DocumentDetail(val documentId: String, val openPageId: String? = null, val openPageQuery: String? = null) : AppRoute

    @Serializable
    data class Capture(val documentId: String? = null, val folderId: String? = null) : AppRoute

    // pageIds only makes sense when documentIds has exactly one entry
    // (Document Detail's page-selection export); null = whole document(s).
    @Serializable
    data class Export(val documentIds: List<String>, val pageIds: List<String>? = null) : AppRoute

    // Always page-scoped (never whole-document) — format is ImageFormat.extension.
    @Serializable
    data class ExportImage(val pageIds: List<String>, val format: String) : AppRoute

    @Serializable
    data object Search : AppRoute

    @Serializable
    data object Trash : AppRoute

    @Serializable
    data object Devices : AppRoute

    @Serializable
    data object Settings : AppRoute

    @Serializable
    data object EmptyDetail : AppRoute

    @Serializable
    data object Logs : AppRoute

    @Serializable
    data object CameraCompatibility : AppRoute

    // folderId is the destination for the picker entry point; null (share-intent entry point, or
    // picker used at the library root) means "import into the library root." destDocId, when set,
    // means "append pages into this existing document" and folderId is ignored.
    @Serializable
    data class Import(
        val uris: List<String>,
        val folderId: String? = null,
        val destDocId: String? = null,
        val enhanceMode: Int = 0,
    ) : AppRoute

    // "New document" vs "existing document/folder" chooser, shown before Import actually runs.
    // currentFolderId carries the picker entry point's current folder as the New-Document default
    // (share-intent entry point has none, so null = library root).
    @Serializable
    data class ImportDestination(val uris: List<String>, val currentFolderId: String? = null) : AppRoute

    // URI order is retained through image review; approved image crops replace only their source
    // URI while PDF entries continue through the existing ImportWorker unchanged.
    @Serializable
    data class ImportImageReview(
        val uris: List<String>,
        val folderId: String? = null,
        val destDocId: String? = null,
        val sessionId: String,
        val pdfIndexes: List<String> = emptyList(),
        val reviewPrepared: Boolean = false,
        val skipCornerDetection: Boolean = false,
    ) : AppRoute

    // pickerForPageId null = plain "manage my signatures" (Library's top-bar entry); non-null =
    // reached from a page's "add signature" action, so picking/drawing/importing one here routes
    // straight into SignaturePlacement for that page instead of just returning to this list.
    @Serializable
    data class SignatureLibrary(val pickerForPageId: String? = null) : AppRoute

    @Serializable
    data class SignatureDraw(val pickerForPageId: String? = null) : AppRoute

    // placementId set = editing/moving/deleting an existing placement; signatureId set (no
    // placementId) = create a new placement of that signature on pageId at a centered default pose.
    @Serializable
    data class SignaturePlacement(val pageId: String, val placementId: String? = null, val signatureId: String? = null) : AppRoute
}
