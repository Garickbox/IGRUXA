/* Sega Mega Drive 68000 Boot Vectors, ROM Header (0x100..0x1FF), and crt0 */

    .section .vectors, "a"
    .long 0x00FFFFFC          /* 0: Initial Supervisor Stack Pointer */
    .long _start              /* 1: Reset PC */
    .long _exc_ignore         /* 2: Bus Error */
    .long _exc_ignore         /* 3: Address Error */
    .long _exc_ignore         /* 4: Illegal Instruction */
    .long _exc_ignore         /* 5: Zero Divide */
    .long _exc_ignore         /* 6: CHK */
    .long _exc_ignore         /* 7: TRAPV */
    .long _exc_ignore         /* 8: Privilege Violation */
    .long _exc_ignore         /* 9: Trace */
    .long _exc_ignore         /* 10: Line 1010 */
    .long _exc_ignore         /* 11: Line 1111 */
    .rept 16
    .long _exc_ignore         /* 12..27: Reserved / Uninit / Spurious / IRQ1..3 */
    .endr
    .long _hblank_handler     /* 28: Level 4 IRQ (HBlank) */
    .long _exc_ignore         /* 29: Level 5 IRQ */
    .long _vblank_handler     /* 30: Level 6 IRQ (VBlank) */
    .long _exc_ignore         /* 31: Level 7 IRQ */
    .rept 32
    .long _exc_ignore         /* 32..63: TRAPs & User Vectors */
    .endr

    .section .header, "a"
    .ascii "SEGA MEGA DRIVE "                                 /* 0x100 (16) */
    .ascii "(C)GRKX 2026.DEC"                                 /* 0x110 (16) */
    .ascii "HOLLOW KNIGHT: CROSSROADS 16-BIT                " /* 0x120 (48) */
    .ascii "HOLLOW KNIGHT: CROSSROADS 16-BIT                " /* 0x150 (48) */
    .ascii "GM IGX00001-00"                                   /* 0x180 (14) */
    .word  0x0000                                             /* 0x18E (2) Checksum patched post-link */
    .ascii "J6              "                                 /* 0x190 (16) 3-btn + 6-btn pad */
    .long  0x00000000                                         /* 0x1A0 (4) ROM Start */
    .long  0x0003FFFF                                         /* 0x1A4 (4) ROM End patched post-link */
    .long  0x00FF0000                                         /* 0x1A8 (4) RAM Start */
    .long  0x00FFFFFF                                         /* 0x1AC (4) RAM End */
    .ascii "            "                                     /* 0x1B0 (12) No SRAM */
    .ascii "            "                                     /* 0x1BC (12) Modem */
    .ascii "16-BIT PORT FOR IGRUXA EMULATOR         "         /* 0x1C8 (40) Notes */
    .ascii "JUE             "                                 /* 0x1F0 (16) Region */

    .section .text
    .globl _start
    .globl _enable_irqs
    .extern main
    .extern vblank_count

_start:
    move.w  #0x2700, %sr      /* Mask all interrupts during init */

    /* TMSS unlock on Model 1 VA5+ / Model 2 hardware */
    move.b  0x00A10001, %d0
    andi.b  #0x0F, %d0
    beq.s   1f
    move.l  #0x53454741, 0x00A14000
1:
    /* Deassert Z80 reset and request Z80 bus so 68K owns YM2612 safely */
    move.w  #0x0100, 0x00A11200
    move.w  #0x0100, 0x00A11100

    /* Copy .data from ROM (_etext) to RAM (_sdata.._edata) */
    lea     _sdata, %a0
    lea     _edata, %a1
    lea     _etext, %a2
2:
    cmpa.l  %a1, %a0
    bcc.s   3f
    move.b  (%a2)+, (%a0)+
    bra.s   2b
3:
    /* Clear .bss (_sbss.._ebss) */
    lea     _sbss, %a0
    lea     _ebss, %a1
4:
    cmpa.l  %a1, %a0
    bcc.s   5f
    clr.b   (%a0)+
    bra.s   4b
5:
    jsr     main
6:
    bra.s   6b

_enable_irqs:
    move.w  #0x2000, %sr
    rts

_hblank_handler:
_exc_ignore:
    rte

_vblank_handler:
    addq.l  #1, vblank_count
    rte
