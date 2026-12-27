package com.redisense.rediscan.core.storage

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.util.UUID

/** Copy-verify-switch, never delete the old library or overwrite an unrelated destination. */
internal fun copyLibraryRootVerified(source: File, destination: File) {
    val src = source.canonicalFile
    val dst = destination.canonicalFile
    require(src != dst && !dst.toPath().startsWith(src.toPath()) && !src.toPath().startsWith(dst.toPath()))
    check(!Files.isSymbolicLink(source.toPath()) && !Files.isSymbolicLink(destination.toPath()))
    check(src.isDirectory) { "Old library is not a directory" }
    check(dst.isDirectory || dst.mkdirs()) { "Cannot create new library folder" }
    val entries = mutableListOf<File>()
    val pending = ArrayDeque<File>().apply { add(src) }
    while (pending.isNotEmpty()) {
        val entry = pending.removeFirst()
        check(!Files.isSymbolicLink(entry.toPath())) { "Library contains a symbolic link; migration stopped" }
        check(entry.canonicalFile.toPath().startsWith(src.toPath())) { "Invalid source path" }
        entries += entry
        if (entry.isDirectory) {
            val children = entry.listFiles() ?: error("Cannot read library subfolder: ${entry.name}")
            pending.addAll(children)
        } else check(entry.isFile) { "Cannot read library entry: ${entry.name}" }
    }
    for (entry in entries) {
        check(!Files.isSymbolicLink(entry.toPath())) { "Library contains a symbolic link; migration stopped" }
        val target = File(dst, entry.relativeTo(src).path)
        check(target.canonicalFile.toPath().startsWith(dst.toPath())) { "Invalid destination path" }
        if (entry.isDirectory) {
            check(target.isDirectory || target.mkdirs()) { "Cannot create library subfolder" }
        } else {
            check(entry.isFile) { "Cannot copy library entry" }
            if (target.exists()) {
                check(target.isFile && sameContents(entry, target)) { "Destination contains a different file: ${target.name}" }
                continue
            }
            val staging = File(target.parentFile, ".rediscan-migrate-${UUID.randomUUID()}.tmp")
            try {
                FileOutputStream(staging).use { out -> entry.inputStream().use { it.copyTo(out) }; out.fd.sync() }
                check(sameContents(entry, staging)) { "Library copy verification failed" }
                check(!target.exists() && staging.renameTo(target)) { "Cannot commit library copy" }
            } finally { staging.delete() }
        }
    }
    // A copy is not considered complete until every source file verifies at its final path.
    for (entry in entries.filter { it.isFile }) {
        check(sameContents(entry, File(dst, entry.relativeTo(src).path))) { "Final library verification failed" }
    }
}

private fun sameContents(a: File, b: File): Boolean {
    if (!b.isFile || a.length() != b.length()) return false
    fun digest(file: File): ByteArray {
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                hash.update(buffer, 0, count)
            }
        }
        return hash.digest()
    }
    return digest(a).contentEquals(digest(b))
}
