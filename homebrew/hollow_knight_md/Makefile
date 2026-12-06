CC      = m68k-linux-gnu-gcc
AS      = m68k-linux-gnu-gcc
LD      = m68k-linux-gnu-ld
OBJCOPY = m68k-linux-gnu-objcopy

CFLAGS  = -m68000 -O2 -std=c99 -ffreestanding -fno-pic -fno-stack-protector -fomit-frame-pointer -Wall -Wextra
ASFLAGS = -m68000 -c

OBJS    = crt0.o math68k.o hal_md.o audio_md.o game.o main.o
TARGET  = sega__Hollow_Knight_Crossroads.gen

all: $(TARGET)

crt0.o: crt0.S
	$(AS) $(ASFLAGS) $< -o $@

%.o: %.c art_data.h world_data.h hal_md.h game.h
	$(CC) $(CFLAGS) -c $< -o $@

rom.elf: $(OBJS) md.ld
	$(LD) -T md.ld $(OBJS) -o $@

$(TARGET): rom.elf fix_rom.py
	$(OBJCOPY) -O binary $< $@
	python3 fix_rom.py $@

clean:
	rm -f $(OBJS) rom.elf $(TARGET)
