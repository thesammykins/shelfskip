#pragma once
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif
typedef struct ShelfskipHost ShelfskipHost;
ShelfskipHost *shelfskip_new(const char *data, const char *cache, int64_t window);
void shelfskip_send(ShelfskipHost *host, const char *json);
char *shelfskip_poll(ShelfskipHost *host);
char *shelfskip_check_mpv(void);
void shelfskip_free(char *message);
void shelfskip_drop(ShelfskipHost *host);
#ifdef __APPLE__
int32_t shelfskip_render(ShelfskipHost *host, int32_t width, int32_t height);
#endif
#ifdef __cplusplus
}
#endif
