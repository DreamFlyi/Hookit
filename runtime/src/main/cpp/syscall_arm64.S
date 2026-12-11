.text
.p2align 2
.global hookit_syscall6
.hidden hookit_syscall6
.type hookit_syscall6, %function
hookit_syscall6:
    .cfi_startproc
    hint #34 // BTI c; a NOP on older CPUs.
    mov x8, x0
    mov x0, x1
    mov x1, x2
    mov x2, x3
    mov x3, x4
    mov x4, x5
    mov x5, x6
    svc #0
    ret
    .cfi_endproc
.size hookit_syscall6, .-hookit_syscall6
.section .note.GNU-stack,"",%progbits
