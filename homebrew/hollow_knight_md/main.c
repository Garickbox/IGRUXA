#ifndef HOST_TEST
#include "hal_md.h"
#include "game.h"

int main(void) {
    game_init();

    while (1) {
        uint16_t pad = hal_read_pad();
        game_step(pad);
        game_render();
        hal_wait_vblank();
        hal_flush_vblank();
        audio_tick();
    }

    return 0;
}
#endif
