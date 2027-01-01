/* SPDX-License-Identifier: GPL-3.0-or-later */
/* Places the parts of scene.c inside the functions of the library that they replace, and in the unused end of the
   last page of its code. */
find = 0x69140; exp2f = 0x69f60; sinf = 0x6a730; raw_start = 0x5dd80; raw_end = 0x5e19e;
SECTIONS {
  .e 0x4a6d5 : { *(.text.look) }
  ASSERT(SIZEOF(.e) <= 0x102, "part e is too long")
  .a 0x5ec40 : { *(.text.calculate) *(.text.side) *(.text.shake) *(.text.unpack) *(.rodata*) }
  ASSERT(SIZEOF(.a) <= 0x650, "part a is too long")
  .b 0x5f315 : { *(.text.across) *(.text.down) *(.text.sys*) *(.text.map) }
  ASSERT(SIZEOF(.b) <= 0x12b, "part b is too long")
  .c 0x5f445 : { *(.text.pass) }
  ASSERT(SIZEOF(.c) <= 0x10b, "part c is too long")
  .d 0x6aac0 : { *(.text.pixel) *(.text.expose) *(.text*) }
  ASSERT(SIZEOF(.d) <= 0x540, "part d is too long")
  /DISCARD/ : { *(.comment) *(.note*) }
}
