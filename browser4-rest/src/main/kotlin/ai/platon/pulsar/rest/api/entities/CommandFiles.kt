package ai.platon.pulsar.rest.api.entities

/**
 * One row of a task workspace listing: `GET /api/commands/{id}/files`.
 *
 * @property name leaf name the console shows (`prices.csv`)
 * @property path absolute path handed back to `GET /api/commands/{id}/file` when the row is
 *   clicked, and to this same endpoint to walk into a directory
 * @property dir true for a directory, so the console renders a folder that opens instead of a
 *   file that previews
 * @property bytes file size (`0` for a directory — a listing is for finding a file, not for
 *   measuring a tree)
 * */
data class CommandFileEntry(
    val name: String,
    val path: String,
    val dir: Boolean = false,
    val bytes: Long = 0,
)

/**
 * One directory of a finished task's workspace, for the console's result panel.
 *
 * The workspace belongs to the backend's disk, so the browser cannot read it: the result panel
 * names "写出的文件" and "工作区" as paths, and this response is what those paths open into.
 *
 * @property taskId the task whose workspace was listed
 * @property path the directory that was listed (absolute), or `null` when nothing could be
 * @property parent the browsable parent, `null` at the workspace boundary so the console does
 *   not offer a step that would leave the task's own directory
 * @property entries directories first, then files, each group by name
 * @property error set only when the request was refused (`400`), so the console can say why
 *   instead of showing an empty directory
 * */
data class CommandFileListing(
    val taskId: String,
    val path: String? = null,
    val parent: String? = null,
    val entries: List<CommandFileEntry> = emptyList(),
    val error: String? = null,
)

/**
 * One file of a finished task's workspace: `GET /api/commands/{id}/file`.
 *
 * Paged by bytes rather than lines: a deliverable is usually a small CSV/JSON/Markdown, and a
 * preview only needs the head of a big one. [binary] says the bytes are not text at all, so the
 * console can say so instead of rendering mojibake.
 *
 * @property taskId the task whose workspace was read
 * @property path the file that was read (absolute when it resolved, else the request value)
 * @property name leaf name shown as the dialog title
 * @property parent the file's directory, so "up" from a preview lands in the listing
 * @property bytes size on disk (may exceed the returned [text] — see [truncated])
 * @property truncated true when only the first `maxBytes` were returned
 * @property binary true when the content is not text; [text] is `null` in that case
 * @property text the file's text, or `null` for a binary file or a refused request
 * @property error set only when the request was refused (`400`)
 * */
data class CommandFileContent(
    val taskId: String,
    val path: String,
    val name: String,
    val parent: String? = null,
    val bytes: Long = 0,
    val truncated: Boolean = false,
    val binary: Boolean = false,
    val text: String? = null,
    val error: String? = null,
)
