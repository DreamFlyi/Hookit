.syntax unified
.arm
.text
.p2align 2
.global hookit_syscall6
.hidden hookit_syscall6
.type hookit_syscall6, %function
hookit_syscall6:
    .cfi_startproc
    push {r4, r5, r6, r7}
    .cfi_def_cfa_offset 16
    .cfi_offset r4, -16
    .cfi_offset r5, -12
    .cfi_offset r6, -8
    .cfi_offset r7, -4
    mov r7, r0
    mov r0, r1
    mov r1, r2
    mov r2, r3
    ldr r3, [sp, #16]
    ldr r4, [sp, #20]
    ldr r5, [sp, #24]
    svc #0
    pop {r4, r5, r6, r7}
    .cfi_restore r4
    .cfi_restore r5
    .cfi_restore r6
    .cfi_restore r7
    .cfi_def_cfa_offset 0
    bx lr
    .cfi_endproc
.size hookit_syscall6, .-hookit_syscall6
.section .note.GNU-stack,"",%progbits
