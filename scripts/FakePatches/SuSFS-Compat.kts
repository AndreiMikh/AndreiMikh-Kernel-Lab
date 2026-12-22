#!/usr/bin/env kotlin
import java.io.File
import kotlin.system.exitProcess

// ====================================================
// File Helpers
// ====================================================
// Insert Missing Lines After the First Matching Anchor
fun File.insertAfterFirst(anchor: Regex, vararg newLines: String) {
    if (!exists()) return
    val lines = readLines().toMutableList()
    val missing = newLines.filterNot { wanted -> lines.any { it.trim() == wanted.trim() } }
    if (missing.isEmpty()) return
    val index = lines.indexOfFirst { anchor.containsMatchIn(it) }
    if (index < 0) return
    lines.addAll(index + 1, missing)
    writeText(lines.joinToString("\n") + "\n")
}

// Insert Missing Lines Before the First Matching Anchor
fun File.insertBefore(anchor: Regex, vararg newLines: String) {
    if (!exists()) return
    val lines = readLines().toMutableList()
    val missing = newLines.filterNot { wanted -> lines.any { it.trim() == wanted.trim() } }
    if (missing.isEmpty()) return
    val index = lines.indexOfFirst { anchor.containsMatchIn(it) }
    if (index < 0) return
    lines.addAll(index, missing)
    writeText(lines.joinToString("\n") + "\n")
}

fun File.insertBeforeFirst(anchor: Regex, vararg newLines: String) {
    val out = mutableListOf<String>()
    var inserted = false
    for (line in readLines()) {
        if (!inserted && anchor.containsMatchIn(line)) {
            out.addAll(newLines)
            inserted = true
        }
        out.add(line)
    }
    writeText(out.joinToString("\n") + "\n")
}

// Delete Every Matching Line
fun File.deleteLine(pattern: Regex) {
    val out = readLines().filterNot { pattern.containsMatchIn(it) }
    writeText(out.joinToString("\n") + "\n")
}

// Regex Replacement on Every Line
fun File.replaceEachLine(pattern: Regex, replacement: String) {
    val out = readLines().map { pattern.replace(it, replacement) }
    writeText(out.joinToString("\n") + "\n")
}

// Exact Whole-Line Replacement
fun File.replaceWholeLine(oldLine: String, newLine: String) {
    val out = readLines().map { if (it == oldLine) newLine else it }
    writeText(out.joinToString("\n") + "\n")
}

// ====================================================
// Environment
// ====================================================
// Kernel Branch Name Supplied by Workflow; KMI is Accepted as a Fallback
val kernelModule = System.getenv("KERNELMODULE") ?: System.getenv("KMI") ?: ""
val sublevel = (System.getenv("SUBLEVEL") ?: "0").toIntOrNull() ?: 0
// Mode is Case-Insensitive: Apply | Prepare-Patch | PostFix | Revert
val mode = (args.getOrNull(0) ?: "Apply").lowercase()
val workDir = args.getOrNull(1) ?: "kernel_workspace/kernel_platform/common"

fun f(relPath: String) = File(workDir, relPath)
fun File.rel(): String = this.path.removePrefix("$workDir/").removePrefix("$workDir\\")
// ====================================================
// Logging
// ====================================================
// keep printed names in small letters without underscores
fun String.plain(): String = replace(Regex("_+"), " ").lowercase()
fun logApply(file: File, detail: String) = println("[apply]   ${file.rel().plain()} | $detail")
fun logPostfix(file: File, detail: String) = println("[postfix] ${file.rel().plain()} | $detail")
fun logRevert(file: File, detail: String) = println("[revert]  ${file.rel().plain()} | $detail")

// ====================================================
// Inotify FDInfo
// ====================================================
// Reshape inotify_fdinfo() Into the Form the SUSFS Patch Expects
fun applyFdinfo(file: File) {
    if (!file.exists()) return
    var src = file.readText()
    val helper = """static inline u32 inotify_mark_user_mask(struct fsnotify_mark *mark)
{
	return mark->mask & IN_ALL_EVENTS;
}
"""
    val func = Regex("""(?m)^static void inotify_fdinfo\(struct seq_file \*m, struct fsnotify_mark \*mark\)$""")
    val targetCall = Regex("""seq_printf\(m, "inotify wd:%x ino:%lx sdev:%x mask:%x ignored_mask:0 ",\s*\n[ \t]*inode_mark->wd, inode->i_ino, inode->i_sb->s_dev,\s*\n[ \t]*inotify_mark_user_mask\(mark\)\);""")
    if (!func.containsMatchIn(src)) {
        failFix("fdinfo.c: inotify fdinfo() not found; refusing unsafe compatibility rewrite")
    }
    if (targetCall.containsMatchIn(src) &&
        Regex("""(?m)^static inline u32 inotify_mark_user_mask\(struct fsnotify_mark \*mark\)$""").containsMatchIn(src) &&
        !Regex("""(?m)^\s*u32 mask = mark->mask & IN_ALL_EVENTS;""").containsMatchIn(src)) {
        logApply(file, "already in susfs fdinfo shape")
        return
    }

    val comment = Regex("""(if \(inode\) \{\n)[ \t]*/\*.*?\n[ \t]*\*/[ \t]*\n""", RegexOption.DOT_MATCHES_ALL)
    src = comment.replaceFirst(src, "$1")
    src = Regex("""(?m)^[ \t]*u32 mask = mark->mask & IN_ALL_EVENTS;\n""").replaceFirst(src, "")
    val call = Regex(
        """(?m)([ \t]*)seq_printf\(m, "inotify wd:%x ino:%lx sdev:%x mask:%x ignored_mask:%x ",\n([ \t]*)inode_mark->wd, inode->i_ino, inode->i_sb->s_dev,\n[ \t]*mask, mark->ignored_mask\);"""
    )
    val match = call.find(src)
    if (match != null) {
        src = src.replaceRange(
            match.range,
            """${match.groupValues[1]}seq_printf(m, "inotify wd:%x ino:%lx sdev:%x mask:%x ignored_mask:0 ",
${match.groupValues[2]}inode_mark->wd, inode->i_ino, inode->i_sb->s_dev,
${match.groupValues[2]}inotify_mark_user_mask(mark));"""
        )
    }
    if (!Regex("""(?m)^static inline u32 inotify_mark_user_mask\(struct fsnotify_mark \*mark\)$""").containsMatchIn(src)) {
        src = func.replaceFirst(src, helper + "\n" + "$0")
    }
    if (!targetCall.containsMatchIn(src) || Regex("""(?m)^\s*u32 mask = mark->mask & IN_ALL_EVENTS;""").containsMatchIn(src)) {
        failFix("fdinfo.c: failed to reshape inotify fdinfo() into the susfs patch's expected form")
    }
    file.writeText(src)
    logApply(file, "reshaped inotify fdinfo() to the susfs fake-patch form with an anchored helper and verified call")
}

// ====================================================
// Android 15 / 6.6 (SUBLEVEL <= 30)
// ====================================================

fun applyAndroid15VmaBlock(taskMmu: File, namespace: File) {
    taskMmu.insertAfterFirst(
        Regex("""smap_gather_stats\(vma, &mss, last_vma_end\);"""),
        "last_vma_end = vma->vm_end;"
    )
    logApply(taskMmu, "inserted 'last vma end = vma->vm end;' immediately after the smap gather stats(vma, &mss, last vma end); call")

    val lines = taskMmu.readLines().toMutableList()
    val alreadyBraced = lines.any { it.contains("if (vma->vm_end > last_vma_end) {") }
    if (!alreadyBraced) {
        val ifPattern = Regex("""if\s*\(vma->vm_end > last_vma_end\)\s*$""")
        val trailingParen = Regex("""\)\s*$""")
        var fixed = false
        for (i in lines.indices.reversed()) {
            if (lines[i].contains("last_vma_end = vma->vm_end;")) {
                val ifIndex = (i downTo 0).firstOrNull { ifPattern.containsMatchIn(lines[it]) }
                    ?: failFix("6.6 task mmu.c: case 4 if-anchor not found")
                lines[ifIndex] = trailingParen.replace(lines[ifIndex], ") {")
                lines[i] = "\t" + lines[i]
                lines.add(i + 1, lines[ifIndex].takeWhile { it == '\t' } + "}")
                fixed = true
                break
            }
        }
        if (!fixed) failFix("6.6 task mmu.c: case 4 last vma end anchor not found")
        taskMmu.writeText(lines.joinToString("\n") + "\n")
        logApply(taskMmu, "braced the show smaps rollup case 4 block")
    }

    // Declare Variables After "int ret = 0, copied = 0;"
    taskMmu.insertAfterFirst(
        Regex("""int ret = 0, copied = 0;"""),
        "\tunsigned int nr_subpages = __PAGE_SIZE / PAGE_SIZE;",
        "\tpagemap_entry_t *res = NULL;"
    )
    logApply(taskMmu, "declared 'unsigned int nr subpages = page size / page size;' and 'pagemap entry t *res = null;' right after 'int ret = 0, copied = 0;'")
}

fun revertAndroid15VmaBlock(taskMmu: File, namespace: File) {
    namespace.deleteLine(Regex("""#include <trace/hooks/fs\.h>"""))
    logRevert(namespace, "removed #include <trace/hooks/fs.h>")
    taskMmu.deleteLine(Regex("""unsigned int nr_subpages = __PAGE_SIZE / PAGE_SIZE;"""))
    logRevert(taskMmu, "removed 'unsigned int nr subpages = page size / page size;' declaration")
    taskMmu.deleteLine(Regex("""pagemap_entry_t \*res = NULL;"""))
    logRevert(taskMmu, "removed 'pagemap entry t *res = null;' declaration")
}

// ====================================================
// Failure and SUS MAP Fallback
// ====================================================
fun failFix(msg: String): Nothing {
    System.err.println("[postfix] error: $msg")
    exitProcess(1)
}

fun fixSusMapTaskMmu() {
    val file = f("fs/proc/task_mmu.c")
    if (!file.exists()) return
    var text = file.readText()
    var changed = false

    fun funcRange(sig: String): IntRange? {
        val s = text.indexOf(sig)
        if (s < 0) return null
        val e = text.indexOf("\n}\n", s)
        if (e < 0) return null
        return s until (e + 3)
    }

    val smapRange = funcRange("static int show_smap(struct seq_file *m, void *v)")
    if (smapRange != null) {
        val body = text.substring(smapRange.first, smapRange.last + 1)
        if (!body.contains("SUSFS_IS_INODE_SUS_MAP")) {
            val anchor = Regex("""(?m)^[ \t]*(if \(!vma_(data_)?pages\(vma\)\)|smap_gather_stats\()""")
            val m = anchor.find(body) ?: failFix("show smap: anchor not found")
            val block = "#ifdef CONFIG_KSU_SUSFS_SUS_MAP\n" +
                "\tif (vma->vm_file) {\n" +
                "\t\tif (SUSFS_IS_INODE_SUS_MAP(file_inode(vma->vm_file)))\n" +
                "\t\t\treturn 0;\n" +
                "\t}\n" +
                "#endif // #ifdef CONFIG_KSU_SUSFS_SUS_MAP\n\n"
            val nb = body.substring(0, m.range.first) + block + body.substring(m.range.first)
            text = text.substring(0, smapRange.first) + nb + text.substring(smapRange.last + 1)
            changed = true
            logPostfix(file, "inserted sus map check at the top of show smap()")
        }
    }

    val rollRange = funcRange("static int show_smaps_rollup(struct seq_file *m, void *v)")
    if (rollRange != null) {
        val body = text.substring(rollRange.first, rollRange.last + 1)
        if (!body.contains("SUSFS_IS_INODE_SUS_MAP")) {
            val oldCall = Regex("""(?m)^([ \t]+)smap_gather_stats\(vma, &mss, (0|last_vma_end)\);$""")
            val oldCallCount = oldCall.findAll(body).count()
            val nb: String
            if (oldCallCount > 0) {
                if (oldCallCount != 3) failFix("show smaps rollup: expected 3 pre-refactor smap gather stats() calls, found $oldCallCount")
                nb = oldCall.replace(body) { mr ->
                    val indent = mr.groupValues[1]
                    val off = mr.groupValues[2]
                    "#ifdef CONFIG_KSU_SUSFS_SUS_MAP\n" +
                        "${indent}if (!vma->vm_file || !(SUSFS_IS_INODE_SUS_MAP(file_inode(vma->vm_file))))\n" +
                        "#endif\n" +
                        "${indent}\tsmap_gather_stats(vma, &mss, $off);"
                }
                logPostfix(file, "guarded smap gather stats() calls in show smaps rollup() with sus map check (pre-refactor structure)")
            } else {
                val ifRe = Regex("""(?m)^([ \t]*)if \(vma->vm_start < last_vma_end\)""")
                val endRe = Regex("""(?m)^[ \t]*last_vma_end = vma->vm_end;$""")
                val m1 = ifRe.find(body)
                val m2 = endRe.find(body)
                if (m1 == null || m2 == null || m2.range.first < m1.range.first) {
                    failFix("show smaps rollup: anchors not found")
                }
                val ind = m1.groupValues[1]
                val blk1 = "#ifdef CONFIG_KSU_SUSFS_SUS_MAP\n" +
                    "${ind}if (vma->vm_file && SUSFS_IS_INODE_SUS_MAP(file_inode(vma->vm_file)))\n" +
                    "${ind}\tgoto bypass_orig_flow;\n" +
                    "#endif // #ifdef CONFIG_KSU_SUSFS_SUS_MAP\n\n"
                val blk2 = "#ifdef CONFIG_KSU_SUSFS_SUS_MAP\n" +
                    "bypass_orig_flow:\n" +
                    "#endif // #ifdef CONFIG_KSU_SUSFS_SUS_MAP\n"
                nb = body.substring(0, m1.range.first) + blk1 +
                    body.substring(m1.range.first, m2.range.first) + blk2 +
                    body.substring(m2.range.first)
                logPostfix(file, "inserted bypass orig flow sus map skip in show smaps rollup() (refactored structure)")
            }
            text = text.substring(0, rollRange.first) + nb + text.substring(rollRange.last + 1)
            changed = true
        }
    }

    if (changed) {
        file.writeText(text)
        val rej = f("fs/proc/task_mmu.c.rej")
        if (rej.exists()) {
            rej.delete()
            logPostfix(rej, "removed stale .rej after manual sus map port")
        }
    }
}

// ====================================================
// Android 16 / 6.12 Patch Preparation
// ====================================================
// Adapt the SUSFS Patch Text to the Source Layout Before it is Applied
fun preparePatch(patchFile: File) {
    if (!patchFile.exists()) failFix("susfs patch not found: ${patchFile.path.plain()}")
    val execFile = f("fs/exec.c")
    val mmuFile = f("fs/proc/task_mmu.c")
    if (!execFile.exists() || !mmuFile.exists()) failFix("6.12 compatibility sources are missing")
    val execSource = execFile.readText()
    val mmuSource = mmuFile.readText()
    val oldRollup = mmuSource.contains("\tvma_start = vma->vm_start;\n\tdo {\n") &&
        mmuSource.contains("\t\tsmap_gather_stats(vma, &mss, 0);")
    val sections = Regex("(?m)(?=^diff --git )").split(patchFile.readText()).toMutableList()

    for (i in sections.indices) {
        var section = sections[i]
        if (section.startsWith("diff --git a/fs/exec.c ")) {
            if (!execSource.contains("#include <linux/dma-buf.h>")) {
                val old = " #include <linux/dma-buf.h>\n"
                if (section.split(old).size != 2)
                    failFix("6.12 patch: unexpected fs/exec.c dma-buf include hunk")
                section = section.replaceFirst(old, "")
                val hunk = Regex("""(?m)^@@ -(\d+),(\d+) \+(\d+),(\d+) @@""")
                val m = hunk.find(section) ?: failFix("6.12 patch: fs/exec.c hunk header not found")
                val oldCount = m.groupValues[2].toInt()
                val newCount = m.groupValues[4].toInt()
                section = section.replaceRange(m.range, "@@ -${m.groupValues[1]},${oldCount - 1} +${m.groupValues[3]},${newCount - 1} @@")
            }
        } else if (section.startsWith("diff --git a/fs/proc/task_mmu.c ")) {
            if (mmuSource.contains("if (!vma_pages(vma))")) {
                val old = " \tif (!vma_data_pages(vma))\n"
                if (section.split(old).size != 2) failFix("6.12 patch: unexpected show smap vma pages hunk")
                section = section.replaceFirst(old, " \tif (!vma_pages(vma))\n")
            }
            if (oldRollup) {
                val hunks = Regex("(?m)(?=^@@ )").split(section)
                val kept = mutableListOf(hunks.first())
                var removed = 0
                for (h in hunks.drop(1)) {
                    val header = h.substringBefore('\n')
                    if (header.contains("show_smaps_rollup") &&
                        (h.contains("goto bypass_orig_flow;\n") || h.contains("\n+bypass_orig_flow:\n"))) {
                        removed++
                    } else kept.add(h)
                }
                if (removed != 2) failFix("6.12 patch: expected two show smaps rollup sus map hunks, found $removed")
                section = kept.joinToString("")
            }
        }
        sections[i] = section
    }
    patchFile.writeText(sections.joinToString(""))
    println("[apply]   ${patchFile.name.plain()} | adapted for ${if (oldRollup) "pre-refactor" else "current"} 6.12 smaps rollup and exec.c layout")
}

// ====================================================
// Post-Patch Fixups
// ====================================================
fun applyPostPatchFixups() {
    val taskMmu = f("fs/proc/task_mmu.c")
    if (taskMmu.exists()) {
        val content = taskMmu.readText()
        if (content.contains("VMA_PAD_START(") &&
            !Regex("""#include <linux/pgsize_migration(_inline)?\.h>|define VMA_PAD_START""").containsMatchIn(content)
        ) {
            val lines = taskMmu.readLines().toMutableList()
            lines.addAll(
                1,
                listOf(
                    "#ifndef VMA_PAD_START",
                    "#define VMA_PAD_START(vma) ((vma)->vm_end)",
                    "#endif"
                )
            )
            taskMmu.writeText(lines.joinToString("\n") + "\n")
            logPostfix(taskMmu, "inserted fallback macro '#define vma pad start(vma) ((vma)->vm end)' guarded by #ifndef, because vma pad start() is used but neither pgsize migration(inline).h is included nor the macro is defined on this baseline")
        }

        val content2 = taskMmu.readText()
        if (content2.contains("__fold_filemap_fixup_entry(") &&
            !Regex("""static\s+inline\s+void\s+__fold_filemap_fixup_entry""").containsMatchIn(content2)
        ) {
            val headerFile = f("include/linux/page_size_compat.h")
            val headerDeclaresFn = headerFile.exists() && headerFile.readText().contains("__fold_filemap_fixup_entry")

            if (headerDeclaresFn) {
                if (!content2.contains("#include <linux/page_size_compat.h>")) {
                    val lines = taskMmu.readLines().toMutableList()
                    lines.add(1, "#include <linux/page_size_compat.h>")
                    taskMmu.writeText(lines.joinToString("\n") + "\n")
                    logPostfix(taskMmu, "added #include <linux/page size compat.h>, since that header already declares fold filemap fixup entry() and it was only being called, not defined, in this file")
                }
            } else {
                val lines = taskMmu.readLines().toMutableList()
                val lastIncludeIdx = lines.indexOfLast { it.trimStart().startsWith("#include") }
                val insertAt = if (lastIncludeIdx >= 0) lastIncludeIdx + 1 else 1
                lines.addAll(
                    insertAt,
                    listOf(
                        "#ifndef __fold_filemap_fixup_entry",
                        "static inline void __fold_filemap_fixup_entry(struct vma_iterator *iter, unsigned long *end) { }",
                        "#endif /* __fold_filemap_fixup_entry */"
                    )
                )
                taskMmu.writeText(lines.joinToString("\n") + "\n")
                logPostfix(taskMmu, "inserted a no-op static inline stub 'void fold filemap fixup entry(struct vma iterator *iter, unsigned long *end) { }' after the last #include, because page size compat.h is missing or doesn't declare this symbol on this baseline")
            }
        }
    }

    if (kernelModule == "android12-5.10" || kernelModule == "android13-5.10") {
        val namei = f("fs/namei.c")
        if (namei.exists() && namei.readText().contains("set_nameidata(nd, old_dfd, fake_filename, NULL)")) {
            namei.replaceEachLine(
                Regex("""set_nameidata\(nd, old_dfd, fake_filename, NULL\)"""),
                "set_nameidata(nd, old_dfd, fake_filename)"
            )
            logPostfix(namei, "rewrote 4-arg set nameidata(nd, old dfd, fake filename, null) calls to the 3-arg form set nameidata(nd, old dfd, fake filename) required on this 5.10 baseline")
        }
    }

    if (kernelModule == "android16-6.12") {
        val openC = f("fs/open.c")
        if (openC.exists() && openC.readText().contains("getname_flags(filename, lookup_flags, NULL)")) {
            openC.replaceEachLine(
                Regex("""getname_flags\(filename, lookup_flags, NULL\)"""),
                "getname_flags(filename, lookup_flags)"
            )
            logPostfix(openC, "rewrote 3-arg getname flags(filename, lookup flags, null) calls to the 2-arg form getname flags(filename, lookup flags) required on this 6.12 baseline")
        }
        fixSusMapTaskMmu()
    }
}

// ====================================================
// SUSFS Source Adaptation
// ====================================================
fun adaptSusfsSource() {
    val susfs = f("fs/susfs.c")
    if (!susfs.exists() || kernelModule == "android17-6.18") return
    var src = susfs.readText()
    val oldSwitch = "static struct cred *susfs_switch_to_ksu_domain(void) {"
    val newSwitch = "static struct cred * __maybe_unused susfs_switch_to_ksu_domain(void) {"
    val oldRestore = "static void susfs_restore_creds(struct cred *orig_cred) {"
    val newRestore = "static void __maybe_unused susfs_restore_creds(struct cred *orig_cred) {"
    if (src.contains(oldSwitch)) src = src.replaceFirst(oldSwitch, newSwitch)
    if (src.contains(oldRestore)) src = src.replaceFirst(oldRestore, newRestore)

    val fsHeader = f("include/linux/fs.h")
    val hasIUserNs = fsHeader.exists() && fsHeader.readText().contains("i_user_ns")
    if (!hasIUserNs && src.contains("i_user_ns")) {
        val uidCall = Regex("""i_uid_into_mnt\(i_user_ns\(([^()]*)\),""")
        val count = uidCall.findAll(src).count()
        if (count == 0) failFix("fs/susfs.c references i user ns but no supported i uid into mnt() call was found")
        src = uidCall.replace(src) { "i_uid_into_mnt(&init_user_ns," }
        if (src.contains("i_user_ns")) failFix("fs/susfs.c still contains i user ns references after idmap adaptation")
        logApply(susfs, "rewrote $count legacy i uid into mnt() call(s) to use &init user ns")
    }
    if (src != susfs.readText()) {
        susfs.writeText(src)
        logApply(susfs, "marked susfs credential helpers maybe unused where required")
    }
}

// ====================================================
// Apply / PostFix / Revert
// ====================================================
fun apply() {
    adaptSusfsSource()

    if (kernelModule == "android12-5.10") {
        if (sublevel <= 43) {
            val file = f("fs/proc/base.c")
            file.replaceEachLine(
                Regex("""(int|size_t)\s+this_len\s*=\s*min_t\s*\(\s*\1\s*,"""),
                "size_t this_len = min_t(size_t,"
            )
            logApply(file, "normalized 'this len' declaration and its min t() call to use size t (was declared/cast as int on this baseline)")
        }
        if (sublevel <= 117) {
            applyFdinfo(f("fs/notify/fdinfo.c"))
        }
    }

    if (kernelModule == "android13-5.10") {
        if (sublevel <= 107) {
            applyFdinfo(f("fs/notify/fdinfo.c"))
        }
    }

    if (kernelModule == "android13-5.15") {
        if (sublevel <= 41) {
            val namespace = f("fs/namespace.c")
            namespace.insertAfterFirst(
                Regex("""^#include <linux/shmem_fs\.h>$"""),
                "#include <linux/mnt_idmapping.h>"
            )
            logApply(namespace, "added #include <linux/mnt idmapping.h> directly after #include <linux/shmem fs.h>")

            val openC = f("fs/open.c")
            openC.insertAfterFirst(
                Regex("""^#include <linux/compat\.h>$"""),
                "#include <linux/mnt_idmapping.h>"
            )
            logApply(openC, "added #include <linux/mnt idmapping.h> directly after #include <linux/compat.h>")

            val idmap = f("include/linux/mnt_idmapping.h")
            if (!idmap.exists()) {
                idmap.writeText("/* Stub: mnt idmap helpers live in linux/fs.h on this sublevel. */\n")
                logApply(idmap, "stubbed missing include/linux/mnt idmapping.h")
            }

            applyFdinfo(f("fs/notify/fdinfo.c"))
        }
        if (sublevel >= 123) {
            val memory = f("mm/memory.c")
            memory.deleteLine(Regex("""#include <linux/swap_slots\.h>"""))
            logApply(memory, "removed #include <linux/swap slots.h> (now provided elsewhere on this baseline)")
        }
    }

    if (kernelModule == "android14-6.1") {
        if (sublevel <= 25) {
            val base = f("fs/proc/base.c")
            base.insertAfterFirst(
                Regex("""^#include <trace/events/oom\.h>$"""),
                "#include <trace/hooks/sched.h>"
            )
            logApply(base, "added #include <trace/hooks/sched.h> directly after #include <trace/events/oom.h>")
        }
        if (sublevel <= 141) {
            val base = f("fs/proc/base.c")
            base.insertAfterFirst(
                Regex("""^#include <linux/cpufreq_times\.h>$"""),
                "#include <linux/dma-buf.h>"
            )
            logApply(base, "added #include <linux/dma-buf.h> directly after #include <linux/cpufreq times.h>")
        }
    }

    if (kernelModule == "android15-6.6") {
        if (sublevel <= 30) {
            applyAndroid15VmaBlock(f("fs/proc/task_mmu.c"), f("fs/namespace.c"))
        }
        if (sublevel <= 57) {
            val memory = f("mm/memory.c")
            memory.insertAfterFirst(
                Regex("""^#include <linux/sched/sysctl\.h>$"""),
                "#include <linux/zswap.h>"
            )
            logApply(memory, "added #include <linux/zswap.h> directly after #include <linux/sched/sysctl.h>")
        }
        if (sublevel <= 92) {
            val base = f("fs/proc/base.c")
            base.insertAfterFirst(
                Regex("""^#include <linux/cpufreq_times\.h>$"""),
                "#include <linux/dma-buf.h>"
            )
            logApply(base, "added #include <linux/dma-buf.h> directly after #include <linux/cpufreq times.h>")
        }
    }

    if (kernelModule == "android16-6.12") {
        if (sublevel <= 38) {
            val exec = f("fs/exec.c")
            exec.insertAfterFirst(Regex("""^#include <linux/ksm\.h>$"""), "#include <linux/dma-buf.h>")
            logApply(exec, "added #include <linux/dma-buf.h> after <linux/ksm.h>")
        }
        if (sublevel >= 58) {
            val exec = f("fs/exec.c")
            exec.deleteLine(Regex("""^#include <linux/dma-buf\.h>$"""))
            logApply(exec, "removed #include <linux/dma-buf.h>")
        }
        if (sublevel >= 69) {
            val taskMmu = f("fs/proc/task_mmu.c")
            taskMmu.replaceEachLine(Regex("""vma_data_pages"""), "vma_pages")
            logApply(taskMmu, "renamed all occurrences of vma data pages to vma pages (upstream helper rename on this baseline)")
        }
    }

}

fun postfix() {
    applyPostPatchFixups()
    if (kernelModule != "android17-6.18") {
        val fdinfo = f("fs/notify/fdinfo.c")
        if (fdinfo.exists()) {
            var src = fdinfo.readText()
            val wide = Regex("""static void show_fdinfo\(struct seq_file \*m, struct file \*f,\s*\n\s*void \(\*show\)\(struct seq_file \*m,\s*\n\s*struct fsnotify_mark \*mark,\s*\n\s*struct file \*file\)\)""")
            val fan2 = Regex("""static void fanotify_fdinfo\(struct seq_file \*m, struct fsnotify_mark \*mark\)""")
            val fan3 = Regex("""static void fanotify_fdinfo\(struct seq_file \*m, struct fsnotify_mark \*mark,\s*\n?\s*struct file \*file\)""")
            if (wide.containsMatchIn(src) && !fan3.containsMatchIn(src) && fan2.containsMatchIn(src)) {
                src = fan2.replaceFirst(src, "static void fanotify_fdinfo(struct seq_file *m, struct fsnotify_mark *mark,\n\t\t\t     struct file *file)")
                fdinfo.writeText(src)
                logPostfix(fdinfo, "widened fanotify fdinfo() to match the susfs show fdinfo() callback")
            }
        }
    }
}

fun revert() {
    if (kernelModule == "android12-5.10") {
        if (sublevel <= 43) {
            val file = f("fs/proc/base.c")
            file.replaceWholeLine(
                "size_t this_len = min_t(size_t, count, PAGE_SIZE);",
                "int this_len = min_t(int, count, PAGE_SIZE);"
            )
            logRevert(file, "restored 'int this len = min t(int, count, page size);' declaration, undoing the size t normalization")
        }
    }

    if (kernelModule == "android13-5.15") {
        if (sublevel <= 41) {
            val namespace = f("fs/namespace.c")
            namespace.deleteLine(Regex("""#include <linux/mnt_idmapping\.h>$"""))
            logRevert(namespace, "removed #include <linux/mnt idmapping.h>")

            val openC = f("fs/open.c")
            openC.deleteLine(Regex("""#include <linux/mnt_idmapping\.h>$"""))
            logRevert(openC, "removed #include <linux/mnt idmapping.h>")

        }
        if (sublevel >= 123) {
            val memory = f("mm/memory.c")
            memory.insertBefore(
                Regex("""#ifdef CONFIG_KSU_SUSFS_SUS_MAP"""),
                "#include <linux/swap_slots.h>"
            )
            logRevert(memory, "restored #include <linux/swap slots.h> directly before #ifdef config ksu susfs sus map")
        }
    }

    if (kernelModule == "android14-6.1") {
        if (sublevel <= 25) {
            val base = f("fs/proc/base.c")
            base.deleteLine(Regex("""^#include <trace/hooks/sched\.h>$"""))
            logRevert(base, "removed #include <trace/hooks/sched.h>")
        }
        if (sublevel <= 141) {
            val base = f("fs/proc/base.c")
            base.deleteLine(Regex("""^#include <linux/dma-buf\.h>$"""))
            logRevert(base, "removed #include <linux/dma-buf.h>")
        }
    }

    if (kernelModule == "android15-6.6") {
        if (sublevel <= 30) {
            revertAndroid15VmaBlock(f("fs/proc/task_mmu.c"), f("fs/namespace.c"))
        }
        if (sublevel <= 57) {
            val memory = f("mm/memory.c")
            memory.deleteLine(Regex("""^#include <linux/zswap\.h>$"""))
            logRevert(memory, "removed #include <linux/zswap.h>")
        }
        if (sublevel <= 92) {
            val base = f("fs/proc/base.c")
            base.deleteLine(Regex("""^#include <linux/dma-buf\.h>$"""))
            logRevert(base, "removed #include <linux/dma-buf.h>")
        }
    }

    if (kernelModule == "android16-6.12") {
        if (sublevel <= 38) {
            val exec = f("fs/exec.c")
            exec.deleteLine(Regex("""^#include <linux/dma-buf\.h>$"""))
            logRevert(exec, "removed #include <linux/dma-buf.h>")
        }
        if (sublevel >= 58) {
            val exec = f("fs/exec.c")
            exec.insertAfterFirst(Regex("""^#include """), "#include <linux/dma-buf.h>")
            logRevert(exec, "restored #include <linux/dma-buf.h> directly after the first #include line")
        }
        if (sublevel >= 69) {
            val taskMmu = f("fs/proc/task_mmu.c")
            taskMmu.replaceEachLine(Regex("""vma_pages"""), "vma_data_pages")
            logRevert(taskMmu, "renamed all occurrences of vma pages back to vma data pages")
        }
    }
}

// ====================================================
// Execution
// ====================================================
try {
    when (mode) {
        "apply" -> apply()
        "prepare-patch" -> preparePatch(File(args.getOrNull(2) ?: ""))
        "postfix" -> postfix()
        "revert" -> revert()
        else -> {
            println("usage: <script> <apply|prepare-patch|postfix|revert> [workdir] [patchfile]")
            exitProcess(1)
        }
    }
    println("🚀 susfs compatibility: $mode completed (android and kernel version = $kernelModule, sublevel = $sublevel)")
} catch (e: Exception) {
    System.err.println("⚠️ fake patches failed: ${e.message.toString().plain()}")
    exitProcess(1)
}
