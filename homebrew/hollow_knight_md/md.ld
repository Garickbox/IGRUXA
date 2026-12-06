OUTPUT_ARCH(m68k)
ENTRY(_start)

MEMORY
{
    rom (rx)  : ORIGIN = 0x00000000, LENGTH = 0x00400000
    ram (rwx) : ORIGIN = 0x00FF0000, LENGTH = 0x00010000
}

SECTIONS
{
    .text 0x00000000 : {
        KEEP(*(.vectors))
        KEEP(*(.header))
        . = 0x00000200;
        *(.text*)
        *(.rodata*)
        . = ALIGN(4);
        _etext = .;
    } > rom

    .data 0x00FF0000 : AT(_etext) {
        _sdata = .;
        *(.data*)
        . = ALIGN(4);
        _edata = .;
    } > ram

    .bss : {
        _sbss = .;
        *(.bss*)
        *(COMMON)
        . = ALIGN(4);
        _ebss = .;
    } > ram
}
