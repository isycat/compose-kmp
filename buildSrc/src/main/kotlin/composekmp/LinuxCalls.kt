package composekmp

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The functions of a Linux system library, as C that finds each in the library on its first call.
 *
 * A Kotlin/Native library that carries them links wherever it is used, on every host, with no library or linker option of
 * the program's own. The program then loads the system's real library by its name (libX11.so.6), and only if it calls it.
 */
object LinuxCalls {
    private const val DYNAMIC = 6
    private const val DYNSYM = 11
    private const val SONAME = 14L

    /** The C source for every function the x86-64 [library] exports. */
    fun source(library: File): String {
        val (name, functions) = read(library)
        return CALLS.replace("LIBRARY", name) + functions.joinToString("\n", postfix = "\n") { "CALL($it)" }
    }

    // CALL gives each function sections of its own, so that a program keeps only those it calls. The function jumps to the
    // address in its slot; while that is empty, `find` first fills it, with every register that can hold an argument kept.
    private val CALLS = """
        #include <dlfcn.h>
        #include <stdio.h>
        #include <stdlib.h>

        struct slot { void *function; const char *name; };

        __attribute__((used)) static void *look_up(struct slot *slot) {
            static void *library;
            if (!library) library = dlopen("LIBRARY", RTLD_LAZY | RTLD_GLOBAL);
            void *function = library ? dlsym(library, slot->name) : NULL;
            if (!function) {
                const char *error = dlerror();
                fprintf(stderr, "%s\n", error ? error : "LIBRARY could not be loaded");
                abort();
            }
            return slot->function = function;
        }

        __asm__(
            ".section .text.find,\"ax\",@progbits\n"
            "find:\n"
            "    pushq %rbp\n"
            "    movq %rsp, %rbp\n"
            "    andq ${'$'}-16, %rsp\n"
            "    subq ${'$'}192, %rsp\n"
            "    movq %rax, 0(%rsp)\n    movq %rdi, 8(%rsp)\n    movq %rsi, 16(%rsp)\n    movq %rdx, 24(%rsp)\n"
            "    movq %rcx, 32(%rsp)\n    movq %r8, 40(%rsp)\n    movq %r9, 48(%rsp)\n    movq %r10, 56(%rsp)\n"
            "    movaps %xmm0, 64(%rsp)\n    movaps %xmm1, 80(%rsp)\n    movaps %xmm2, 96(%rsp)\n    movaps %xmm3, 112(%rsp)\n"
            "    movaps %xmm4, 128(%rsp)\n    movaps %xmm5, 144(%rsp)\n    movaps %xmm6, 160(%rsp)\n    movaps %xmm7, 176(%rsp)\n"
            "    movq %r11, %rdi\n"
            "    call look_up\n"
            "    movq %rax, %r11\n"
            "    movq 0(%rsp), %rax\n    movq 8(%rsp), %rdi\n    movq 16(%rsp), %rsi\n    movq 24(%rsp), %rdx\n"
            "    movq 32(%rsp), %rcx\n    movq 40(%rsp), %r8\n    movq 48(%rsp), %r9\n    movq 56(%rsp), %r10\n"
            "    movaps 64(%rsp), %xmm0\n    movaps 80(%rsp), %xmm1\n    movaps 96(%rsp), %xmm2\n    movaps 112(%rsp), %xmm3\n"
            "    movaps 128(%rsp), %xmm4\n    movaps 144(%rsp), %xmm5\n    movaps 160(%rsp), %xmm6\n    movaps 176(%rsp), %xmm7\n"
            "    leave\n"
            "    jmp *%r11\n"
            ".text\n"
        );

        #define CALL(name) __asm__( \
            ".section .rodata.name." #name ",\"a\",@progbits\n" \
            ".Lname_" #name ": .asciz \"" #name "\"\n" \
            ".section .data.rel.slot." #name ",\"aw\",@progbits\n" \
            ".balign 8\n" \
            ".Lslot_" #name ": .quad 0, .Lname_" #name "\n" \
            ".section .text.call." #name ",\"ax\",@progbits\n" \
            ".globl " #name "\n" \
            ".hidden " #name "\n" \
            ".type " #name ", @function\n" \
            #name ":\n" \
            "    movq .Lslot_" #name "(%rip), %r11\n" \
            "    testq %r11, %r11\n" \
            "    je 1f\n" \
            "    jmp *%r11\n" \
            "1:  leaq .Lslot_" #name "(%rip), %r11\n" \
            "    jmp find\n" \
            ".size " #name ", . - " #name "\n" \
            ".text\n");

    """.trimIndent()

    /** The name the x86-64 [library] is loaded by, and the functions it exports. */
    private fun read(library: File): Pair<String, List<String>> {
        val elf = ByteBuffer.wrap(library.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        check(elf.getInt(0) == 0x464C457F && elf.get(4).toInt() == 2 && elf.getShort(18).toInt() == 62) { "$library is not an x86-64 library" }
        class Section(at: Int) {
            val type = elf.getInt(at + 4)
            val offset = elf.getLong(at + 24).toInt()
            val size = elf.getLong(at + 32).toInt()
            val link = elf.getInt(at + 40)
        }
        val sections = List(elf.getShort(60).toInt()) { Section(elf.getLong(40).toInt() + it * 64) }
        fun string(table: Section, at: Int): String {
            val start = table.offset + at
            var end = start
            while (elf.get(end) != 0.toByte()) end++
            return String(elf.array(), start, end - start, Charsets.US_ASCII)
        }
        val dynamic = sections.first { it.type == DYNAMIC }
        val name = (dynamic.offset until dynamic.offset + dynamic.size step 16).first { elf.getLong(it) == SONAME }
        val table = sections.first { it.type == DYNSYM }
        val functions = (table.offset until table.offset + table.size step 24).mapNotNull { at ->
            val info = elf.get(at + 4).toInt()
            // Global and weak functions the library defines and others may see, but its loader's own two.
            val exported = info shr 4 in 1..2 && info and 15 == 2 && elf.getShort(at + 6).toInt() != 0 && elf.get(at + 5).toInt() and 3 in listOf(0, 3)
            if (exported) string(sections[table.link], elf.getInt(at)) else null
        }
        return string(sections[dynamic.link], elf.getLong(name + 8).toInt()) to (functions.toSortedSet() - setOf("_init", "_fini")).toList()
    }
}
