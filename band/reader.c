/* Reader: documents, text and pictures on the Galaxy Fit3, sent by the "Fit3 Reader" phone app. SPDX-License-Identifier: Apache-2.0
 *
 * Files (little endian). The phone writes index.bin and the chunks; the band writes only state.bin and empties chunks it no longer needs.
 *   /user/rd/index.bin   IndexFile: which document sits in which of RD_DOCS slots
 *   /user/rd/state.bin   StateFile: last page, last opened, deleted (small, written only when leaving a document, deleting or cleaning)
 *   /user/rd/sSSCCC.bin  chunk CCC of slot SS: "RDC1", gen, u16 first page, u16 page count n, n+1 offsets, then the pages
 *   page: u8 type, u8 0, u16 w, u16 h, u16 0, u32 length, u32 crc32(payload), payload
 *     type 1: 4-bit ink coverage (0 paper, 15 ink), two pixels per byte, high nibble left, rows padded to bytes, as one LZ4 block
 *     type 2: 256 RGB565 colours, 4096-byte RGB444 lookup, baseline JPEG (the Photo app's scheme, Fit3-Workbench)
 * Only firmware calls already used by released apps are made. There is no seek and no unlink: a chunk is emptied by opening it for writing. */
#include "ui.h"
#include <stddef.h>
static void *rd_memset(void *d, int c, size_t n) { u8 *p = (u8 *)d; while (n--) { *p++ = (u8)c; __asm__ volatile("" ::: "memory"); } return d; }
#include "third_party/tjpgd/tjpgd.h"
#define memset rd_memset
#include "third_party/tjpgd/tjpgd.c"
#undef memset

#define lv_obj_invalidate(o) F(0x2c2782a8, void, (lv_obj_t *))(o)
#define lv_indev_get_point(i, p) F(0x2c279310, void, (lv_indev_t *, void *))(i, p)
#define keep_screen_on() F(0x2c224f2c, void, (void))()
#define EV_PRESSING 2
#define EV_PRESS_LOST 3
#define EV_RELEASED 8
#define FL_GESTURE_BUBBLE (1u << 15)

#ifndef RD_VERSION
#define RD_VERSION "dev"
#endif
#define RD_DIR "/user/rd"
#define RD_INDEX RD_DIR "/index.bin"
#define RD_STATE RD_DIR "/state.bin"
#define RD_DOCS 20u
#define RD_PPC_MAX 16u
#define RD_PAGE_PIX 417024u        /* 768 x 1086 / 2: the largest unpacked page */
#define RD_PACK_MAX 220000u        /* the largest packed page */
#define RD_JHEAD 4608u             /* palette and lookup before a JPEG */
#define RD_JWORK 4096u
#define RD_AWAKE_MS 120000u        /* the screen is kept on this long after the last touch */
#define NONE 0xffffffffu

typedef struct { u32 gen, bytes /* of a slot without pages: what it may still hold */, added; u16 pages; u8 ppc, hw, chunks, kind, flags, pad; char title[44]; } Doc;
typedef struct { u32 magic, crc, clock, count; Doc doc[RD_DOCS]; } IndexFile;
typedef struct { u32 gen, opened; u16 page; u8 flags, pad; } DocState;
typedef struct { u32 magic, crc, clock, light; DocState st[RD_DOCS]; } StateFile;
#define DOC_BUSY 2u                /* Doc.flags: the phone is writing this slot, hands off */
#define ST_DELETED 1u
#define ST_CLEANED 2u              /* told to the phone */
#define ST_SWEPT 4u                /* every possible file of the slot was looked at (since 1.1.2; before, only the recorded ones) */
#define RD_CHUNKS 250u             /* the most files a slot can have */
#define MAGIC_INDEX 0x31584452u    /* "RDX1" */
#define MAGIC_STATE 0x31534452u    /* "RDS1" */
#define MAGIC_CHUNK 0x31434452u    /* "RDC1" */
typedef char check_doc[sizeof(Doc) == 64 ? 1 : -1];
typedef char check_index[sizeof(IndexFile) == 1296 ? 1 : -1];
typedef char check_state[sizeof(StateFile) == 256 ? 1 : -1];

enum { M_LIST = 0, M_SHEET, M_READ };
struct Reader;
typedef struct { struct Reader *r; u32 slot; } Row;
typedef struct Reader {
    IndexFile ix, probe; StateFile st;
    lv_obj_t *box, *sheet, *sheet_t, *page, *image, *msg, *bar, *pill, *pos, *btn[4], *sp[3];
    lv_timer_t *timer; Icon dsc; u16 *frame;
    u8 *pix; u16 *pal; u32 w, h, type;          /* the unpacked page; pal: colours of a type 2 page, at the start of its block */
    u32 slot, want, want_open, cur, loaded, mode, dirty, rebuild, zoom, step, controls;
    u32 t_poll, t_touch, t_tap, clean_slot, clean_chunk, t_hold, hold_clean, freed;
    i32 ox, oy, pt[2], down_x, down_y, last_x, last_y; u32 drift, lp, pressed, row_lp, jump, hold, held;
    char c_msg[TXT_MAX], c_pos[TXT_MAX];
    Row row[RD_DOCS];
} Reader;

/* ---- files ---- */
static void rd_chunk_path(char *o, u32 slot, u32 chunk) { o = put(o, RD_DIR "/s"); o = putn(o, slot, 2); o = putn(o, chunk, 3); put(o, ".bin"); }
static int rd_exact(i32 fd, void *p, u32 n) {
    u32 got = 0; while (got < n) { i32 k = f_read(fd, (u8 *)p + got, n - got); if (k <= 0) return 0; got += (u32)k; }
    return 1;
}
static u32 rd_crc(const void *file, u32 size) { return crc32_update(0, (const u8 *)file + 8, size - 8u); }
static int index_ok(const IndexFile *x) {
    u32 i;
    if (x->magic != MAGIC_INDEX || x->count != RD_DOCS || rd_crc(x, sizeof *x) != x->crc) return 0;
    for (i = 0; i < RD_DOCS; i++) { const Doc *d = &x->doc[i]; if (d->title[43] || (d->pages && (!d->ppc || d->ppc > RD_PPC_MAX || d->pages > (u32)d->ppc * d->chunks))) return 0; }
    return 1;
}
static void state_save(Reader *r) {
    r->st.magic = MAGIC_STATE; r->st.crc = rd_crc(&r->st, sizeof r->st); blob_save(RD_STATE, &r->st, sizeof r->st); r->dirty = 0;
}
/* a slot's state belongs to one document (gen): a new one starts clean */
static void state_match(Reader *r) {
    u32 i; for (i = 0; i < RD_DOCS; i++) if (r->st.st[i].gen != r->ix.doc[i].gen) { fill8(&r->st.st[i], 0, sizeof(DocState)); r->st.st[i].gen = r->ix.doc[i].gen; }
}
static int doc_live(const Reader *r, u32 i) { return r->ix.doc[i].pages && !(r->st.st[i].flags & ST_DELETED); }
static u32 doc_rank(const Reader *r, u32 i) { u32 a = r->ix.doc[i].added, o = r->st.st[i].opened; return a > o ? a : o; }

/* ---- unpacking ---- */
/* one LZ4 block into exactly cap bytes; every read and write is bounded */
static int unlz4(const u8 *s, u32 n, u8 *d, u32 cap) {
    u32 i = 0, o = 0;
    while (i < n) {
        u32 t = s[i++], l = t >> 4, m = t & 15u, off, b;
        if (l == 15u) do { if (i >= n) return 0; b = s[i++]; l += b; } while (b == 255u);
        if (l > n - i || l > cap - o) return 0;
        while (l--) d[o++] = s[i++];
        if (i == n) break;
        if (n - i < 2u) return 0;
        off = (u32)s[i] | ((u32)s[i + 1] << 8); i += 2;
        if (!off || off > o) return 0;
        if (m == 15u) do { if (i >= n) return 0; b = s[i++]; m += b; } while (b == 255u);
        m += 4u; if (m > cap - o) return 0;
        while (m--) { d[o] = d[o - off]; o++; }
    }
    return o == cap;
}
typedef struct { const u8 *jpeg, *lut; u32 length, pos, w, h; u8 *idx; } JIn;
static size_t j_read(JDEC *jd, uint8_t *dst, size_t len) {
    JIn *in = (JIn *)jd->device; u32 n = (u32)len, i; if (n > in->length - in->pos) n = in->length - in->pos;
    if (dst) for (i = 0; i < n; i++) dst[i] = in->jpeg[in->pos + i];
    in->pos += n; return n;
}
static int j_write(JDEC *jd, void *buf, JRECT *q) {
    JIn *in = (JIn *)jd->device; const u16 *p = (const u16 *)buf; u32 x, y;
    if (q->right >= in->w || q->bottom >= in->h || q->left > q->right || q->top > q->bottom) return 0;
    for (y = q->top; y <= q->bottom; y++) for (x = q->left; x <= q->right; x++) {   /* a 2 x 2 dither hides the steps of the coarse lookup; shown 2:1 it averages out */
        u32 c = *p++, t = ((x ^ y) & 1u) * 2u + (y & 1u), r5 = (c >> 11) + (t >> 1), g6 = ((c >> 5) & 63u) + t, b5 = (c & 31u) + (t >> 1);
        if (r5 > 31u) r5 = 31u;
        if (b5 > 31u) b5 = 31u;
        g6 = g6 ? g6 - 1u : 0; if (g6 > 63u) g6 = 63u;
        in->idx[y * in->w + x] = in->lut[((r5 >> 1) << 8) | ((g6 >> 2) << 4) | (b5 >> 1)];
    }
    return 1;
}
static void page_free(Reader *r) { if (r->pix) app_free(r->pix); r->pix = 0; r->pal = 0; r->loaded = 0; }
static int jpeg_page(Reader *r, const u8 *pk, u32 len, u32 w, u32 h) {
    JDEC jd; JIn in; int ok; void *work = app_malloc(RD_JWORK); if (!work) return 0;
    in.jpeg = pk + RD_JHEAD; in.lut = pk + 512; in.length = len - RD_JHEAD; in.pos = 0; in.w = w; in.h = h; in.idx = r->pix + 512; r->pal = (u16 *)(void *)r->pix;
    fill8(r->pix, 0, 512u + w * h); mcopy(r->pix, pk, 512);
    ok = jd_prepare(&jd, j_read, work, RD_JWORK, &in) == JDR_OK && jd.width == w && jd.height == h && jd_decomp(&jd, j_write, 0) == JDR_OK;
    app_free(work); return ok;
}
/* reads page `p` of the open document; 0: shown, else what to say */
static const char *page_load(Reader *r, u32 p) {
    const Doc *d = &r->ix.doc[r->slot]; u32 hd[3], off[RD_PPC_MAX + 1], ph[4], n, k, at, left, w, h, len, size; char path[28]; u8 *pk = 0; i32 fd; const char *bad = "Page damaged";
    page_free(r);
    rd_chunk_path(path, r->slot, p / d->ppc); fd = f_open(path, "r"); if (fd < 0) return "Send it again";
    if (!rd_exact(fd, hd, 12) || hd[0] != MAGIC_CHUNK || hd[1] != d->gen) { f_close(fd); return "Send it again"; }
    n = hd[2] >> 16; k = p % d->ppc;
    if (!n || n > RD_PPC_MAX || (hd[2] & 0xffffu) != p - k || k >= n || !rd_exact(fd, off, 4u * (n + 1u))) goto out;
    at = 12u + 4u * (n + 1u); if (off[0] != at || off[k] < at || off[k] > 4000000u) goto out;
    pk = (u8 *)app_malloc(2048); if (!pk) { bad = "Not enough memory"; goto out; }
    for (left = off[k] - at; left;) { u32 c = left < 2048u ? left : 2048u; if (!rd_exact(fd, pk, c)) goto out; left -= c; }   /* no seek: read past the pages before */
    app_free(pk); pk = 0;
    if (!rd_exact(fd, ph, 16)) goto out;
    r->type = ph[0] & 0xffffu; w = ph[0] >> 16; h = ph[1] & 0xffffu; len = ph[2];
    if (!w || !h || w > 1200u || h > 1200u || !len || len > RD_PACK_MAX || (r->type != 1u && r->type != 2u)) goto out;
    size = r->type == 1u ? ((w + 1u) / 2u) * h : 512u + w * h;
    if (size > RD_PAGE_PIX || (r->type == 2u && len <= RD_JHEAD)) goto out;
    pk = (u8 *)app_malloc(len); if (!pk) { bad = "Not enough memory"; goto out; }
    if (!rd_exact(fd, pk, len) || crc32_update(0, pk, len) != ph[3]) goto out;
    r->pix = (u8 *)app_malloc(size); if (!r->pix) { bad = "Not enough memory"; goto out; }
    if (!(r->type == 1u ? unlz4(pk, len, r->pix, size) : jpeg_page(r, pk, len, w, h))) goto out;
    r->w = w; r->h = h; r->loaded = 1; bad = 0;
out:
    f_close(fd); if (pk) app_free(pk);
    if (bad) page_free(r);
    return bad;
}

/* ---- drawing ---- */
/* step: source pixels per screen pixel, 16.16. The whole page fits at zoom 1; each zoom level halves the step. */
static u32 z_len(u32 n, u32 step) { return (n << 16) / step; }
static i32 clampo(i32 o, u32 len, u32 fl) { if (len <= fl) return -(i32)((fl - len) / 2u); if (o < 0) return 0; return o > (i32)(len - fl) ? (i32)(len - fl) : o; }
static void view_clamp(Reader *r) { r->ox = clampo(r->ox, z_len(r->w, r->step), SCREEN_W); r->oy = clampo(r->oy, z_len(r->h, r->step), SCREEN_H); }
static void view_set(Reader *r, u32 z) {
    u32 a = (r->w << 16) / SCREEN_W, b = (r->h << 16) / SCREEN_H, old = r->zoom; i32 cx = r->ox + SCREEN_W / 2, cy = r->oy + SCREEN_H / 2;
    if (b > a) a = b;
    if (a < 1024u) a = 1024u;
    r->step = a / z; r->zoom = z;
    if (old) { r->ox = cx * (i32)z / (i32)old - SCREEN_W / 2; r->oy = cy * (i32)z / (i32)old - SCREEN_H / 2; }
    view_clamp(r);
    if (z > 1u) lv_obj_clear_flag(r->image, FL_GESTURE_BUBBLE); else lv_obj_add_flag(r->image, FL_GESTURE_BUBBLE);   /* zoomed, a swipe moves the page; else it may be "back" */
}
static u32 ink(const Reader *r, u32 x, u32 y) { u32 b = r->pix[y * ((r->w + 1u) / 2u) + x / 2u]; return x & 1u ? b & 15u : b >> 4; }
static u16 grey(const Reader *r, u32 v) { if (r->st.light) v = 255u - v; return (u16)(((v >> 3) << 11) | ((v >> 2) << 5) | (v >> 3)); }
/* fine: smooth the enlarged letters (not while a finger is moving the page) */
static void draw(Reader *r, int fine) {
    u32 zw, zh, n, x, y, i, j, bar; u16 bg;
    if (!r->loaded) { fill8(r->frame, 0, SCREEN_W * SCREEN_H * 2u); lv_obj_invalidate(r->image); return; }
    zw = z_len(r->w, r->step); zh = z_len(r->h, r->step); n = (r->step + 0x6000u) >> 16; if (!n) n = 1;
    bg = r->type == 1u ? grey(r, 0) : 0;
    for (y = 0; y < SCREEN_H; y++) {
        u16 *d = r->frame + y * SCREEN_W; i32 zy = r->oy + (i32)y; u32 py, sy, fy;
        if (zy < 0 || zy >= (i32)zh) { for (x = 0; x < SCREEN_W; x++) d[x] = bg; continue; }
        py = (u32)zy * r->step; sy = py >> 16; fy = (py >> 12) & 15u; if (sy >= r->h) sy = r->h - 1u;
        for (x = 0; x < SCREEN_W; x++) {
            i32 zx = r->ox + (i32)x; u32 px, sx, fx;
            if (zx < 0 || zx >= (i32)zw) { d[x] = bg; continue; }
            px = (u32)zx * r->step; sx = px >> 16; fx = (px >> 12) & 15u; if (sx >= r->w) sx = r->w - 1u;
            if (n == 1u) {
                if (r->type == 2u) { d[x] = r->pal[r->pix[512u + sy * r->w + sx]]; continue; }
                if (!fine || r->step == 0x10000u) { d[x] = grey(r, ink(r, sx, sy) * 17u); continue; }
                i = sx + 1u < r->w ? sx + 1u : sx; j = sy + 1u < r->h ? sy + 1u : sy;
                d[x] = grey(r, ((ink(r, sx, sy) * (16u - fx) + ink(r, i, sy) * fx) * (16u - fy) + (ink(r, sx, j) * (16u - fx) + ink(r, i, j) * fx) * fy) * 17u >> 8);
            } else {
                u32 c = 0, s = 0, g = 0, b = 0;
                for (j = sy; j < sy + n && j < r->h; j++) for (i = sx; i < sx + n && i < r->w; i++, c++) {
                    if (r->type == 1u) s += ink(r, i, j);
                    else { u32 q = r->pal[r->pix[512u + j * r->w + i]]; s += q >> 11; g += (q >> 5) & 63u; b += q & 31u; }
                }
                d[x] = r->type == 1u ? grey(r, s * 17u / c) : (u16)(((s / c) << 11) | ((g / c) << 5) | (b / c));
            }
        }
    }
    if (r->zoom == 1u && r->ix.doc[r->slot].pages > 1u) {             /* how far through the document, along the bottom edge */
        bar = SCREEN_W * (r->cur + 1u) / r->ix.doc[r->slot].pages;
        for (y = SCREEN_H - 2u; y < SCREEN_H; y++) for (x = 0; x < bar; x++) r->frame[y * SCREEN_W + x] = C_BTN;
    }
    lv_obj_invalidate(r->image);
}

/* ---- the reading screen ---- */
static void show_flag(lv_obj_t *o, int on) { if (on) lv_obj_clear_flag(o, FL_HIDDEN); else lv_obj_add_flag(o, FL_HIDDEN); }
static void controls(Reader *r, u32 on) { r->controls = on; show_flag(r->bar, on != 0); show_flag(r->pill, on != 0); }
static void pos_text(Reader *r, u32 p) { char t[TXT_MAX], *o = putn(t, p + 1u, 1); o = put(o, " / "); putn(o, r->ix.doc[r->slot].pages, 1); set_txt(r->pos, r->c_pos, t); }
static void page_show(Reader *r, u32 p) {
    const char *bad;
    bad = page_load(r, p); r->cur = p; r->zoom = 0; r->ox = r->oy = 0;
    if (!bad) view_set(r, 1);
    else lv_obj_add_flag(r->image, FL_GESTURE_BUBBLE);
    draw(r, 1);
    show_flag(r->msg, bad != 0); if (bad) set_txt(r->msg, r->c_msg, bad);
    pos_text(r, p);
    if (r->st.st[r->slot].page != p) { r->st.st[r->slot].page = (u16)p; r->dirty = 1; }
}
static void turn(Reader *r, int dir) {
    u32 n = r->ix.doc[r->slot].pages;
    if (dir > 0 && r->cur + 1u < n) r->want = r->cur + 1u;
    else if (dir < 0 && r->cur) r->want = r->cur - 1u;
    else motor_once(1, 1);                                            /* the first or last page */
}
static void zoom_to(Reader *r, u32 z) { if (!r->loaded || z < 1u || z > 4u || z == r->zoom) return; view_set(r, z); draw(r, 1); }
static void on_image(lv_event_t *e) {
    Reader *r = (Reader *)lv_event_get_user_data(e); u32 c = lv_event_get_code(e), now; i32 dx, dy, ax, ay;
    if (r->mode != M_READ) return;
    if (c == EV_PRESS_LOST) { r->pressed = 0; return; }
    if (c == EV_LONG_PRESSED) {                                       /* dark or light page */
        if (r->pressed && !r->drift && r->loaded && r->type == 1u) { r->lp = 1; r->st.light = !r->st.light; r->dirty = 1; motor_once(1, 1); draw(r, 1); }
        return;
    }
    if (c != EV_PRESSED && c != EV_PRESSING && c != EV_RELEASED) return;
    now = lv_tick_get(); r->t_touch = now;
    if (c != EV_RELEASED) lv_indev_get_point(lv_indev_get_act(), r->pt);
    if (c == EV_PRESSED) { r->down_x = r->last_x = r->pt[0]; r->down_y = r->last_y = r->pt[1]; r->drift = 0; r->lp = 0; r->pressed = 1; return; }
    if (!r->pressed) return;
    dx = r->pt[0] - r->down_x; dy = r->pt[1] - r->down_y; ax = dx < 0 ? -dx : dx; ay = dy < 0 ? -dy : dy;
    if (ax + ay > 14) r->drift = 1;
    if (c == EV_PRESSING) {
        if (r->drift && r->loaded && r->zoom > 1u && (r->pt[0] != r->last_x || r->pt[1] != r->last_y)) { r->ox -= r->pt[0] - r->last_x; r->oy -= r->pt[1] - r->last_y; view_clamp(r); draw(r, 0); }
        r->last_x = r->pt[0]; r->last_y = r->pt[1]; return;
    }
    r->pressed = 0;
    if (r->lp) { r->lp = 0; return; }
    if (r->drift) {
        r->t_tap = 0;
        if (r->zoom > 1u) draw(r, 1);
        else if (ay > 40 && ay > ax) turn(r, dy < 0 ? 1 : -1);        /* swipe up: next page */
        else if (dx < -40) turn(r, 1);                                /* swipe left: next page; swipe right is the band's back */
        return;
    }
    if (r->zoom <= 1u && r->down_x < SCREEN_W / 4) { turn(r, -1); return; }
    if (r->zoom <= 1u && r->down_x >= SCREEN_W * 3 / 4) { turn(r, 1); return; }
    controls(r, !r->controls);                                        /* the second tap of a double tap undoes the first one's toggle */
    if (r->t_tap && now - r->t_tap < 400u) { r->t_tap = 0; zoom_to(r, r->zoom > 1u ? 1u : 2u); } else r->t_tap = now | 1u;
}
/* a finger sliding along the page number runs through the whole document; the page is loaded when it lifts */
static void on_pill(lv_event_t *e) {
    Reader *r = (Reader *)lv_event_get_user_data(e); u32 c = lv_event_get_code(e), n, p; i32 x;
    if (r->mode != M_READ) return;
    n = r->ix.doc[r->slot].pages;
    if (c == EV_PRESS_LOST) { if (r->jump != NONE) pos_text(r, r->cur); r->jump = NONE; return; }
    if (c == EV_RELEASED) { if (r->jump != NONE && r->jump != r->cur) r->want = r->jump; r->jump = NONE; return; }
    if (c != EV_PRESSED && c != EV_PRESSING) return;
    r->t_touch = lv_tick_get(); lv_indev_get_point(lv_indev_get_act(), r->pt); x = r->pt[0];
    if (c == EV_PRESSED) { r->down_x = x; r->jump = NONE; return; }
    if (r->jump == NONE && x - r->down_x < 10 && r->down_x - x < 10) return;                /* a tap is not a jump */
    x -= 24; if (x < 0) x = 0;
    if (x > SCREEN_W - 48) x = SCREEN_W - 48;
    p = (u32)x * (n - 1u) / (SCREEN_W - 48u); if (p != r->jump) { r->jump = p; pos_text(r, p); }
}
static void on_btn(lv_event_t *e) {
    Reader *r = (Reader *)lv_event_get_user_data(e); lv_obj_t *t = lv_event_get_target(e);
    if (r->mode != M_READ) return;
    switch (lv_event_get_code(e)) {                                   /* holding < or > runs through the pages (hold_tick); the page is loaded when the finger lifts */
        case EV_PRESSED: r->hold = r->held = 0; return;
        case EV_LONG_PRESSED: if (t == r->btn[0] || t == r->btn[3]) { r->hold = t == r->btn[0] ? 1u : 2u; r->held = 1; r->jump = r->cur; } return;
        case EV_RELEASED: if (r->hold && r->jump != NONE && r->jump != r->cur) r->want = r->jump;
            if (r->hold) r->jump = NONE;
            r->hold = 0; return;
        case EV_PRESS_LOST: if (r->hold) { r->hold = 0; r->jump = NONE; pos_text(r, r->cur); } return;
        case EV_CLICKED: if (r->held) return;
            break;
        default: return;
    }
    r->t_touch = lv_tick_get(); if (r->t_tap && r->t_touch - r->t_tap < 400u) return;     /* the second tap of a double tap can land on a button that just appeared */
    if (t == r->btn[0]) turn(r, -1); else if (t == r->btn[1]) zoom_to(r, r->zoom / 2u); else if (t == r->btn[2]) zoom_to(r, r->zoom * 2u); else turn(r, 1);
}
static void hold_tick(Reader *r) {                                    /* slow for the first pages, then through any document in about seven seconds */
    u32 n = r->ix.doc[r->slot].pages, s = ++r->held < 12u ? (r->held & 1u) : n / 100u + 1u;
    if (r->hold == 1u) r->jump = r->jump > s ? r->jump - s : 0; else r->jump = r->jump + s < n ? r->jump + s : n - 1u;
    r->t_touch = lv_tick_get(); pos_text(r, r->jump);
}
static void read_close(Reader *r) {
    r->mode = M_LIST; r->want = r->jump = NONE; r->pressed = r->hold = 0; lv_obj_add_flag(r->page, FL_HIDDEN); page_free(r);
    if (r->dirty) state_save(r);
    r->rebuild = 1; r->t_poll = lv_tick_get() - 3000u;                /* the phone may have changed the index meanwhile: read it before cleaning goes on */
}
static void read_open(Reader *r, u32 slot) {
    DocState *s = &r->st.st[slot];
    if (!doc_live(r, slot)) return;
    if (!r->frame) {
        r->frame = (u16 *)app_malloc(SCREEN_W * SCREEN_H * 2u); if (!r->frame) { motor_once(1, 1); return; }
        fill8(r->frame, 0, SCREEN_W * SCREEN_H * 2u);
        r->dsc.hdr = 4u | (SCREEN_W << 10) | ((u32)SCREEN_H << 21); r->dsc.data_size = SCREEN_W * SCREEN_H * 2u; r->dsc.data = r->frame; r->dsc.pad = 0; lv_img_set_src(r->image, &r->dsc);
    }
    r->slot = slot; r->mode = M_READ; r->t_touch = lv_tick_get(); r->t_tap = 0; r->pressed = 0; r->want = r->jump = NONE;
    s->opened = ++r->st.clock; r->dirty = 1; controls(r, 0); lv_obj_clear_flag(r->page, FL_HIDDEN);
    page_show(r, s->page < r->ix.doc[slot].pages ? s->page : 0);
}

/* ---- the list ---- */
static void on_row(lv_event_t *e) {
    Row *w = (Row *)lv_event_get_user_data(e); Reader *r = w->r; u32 c = lv_event_get_code(e);
    if (r->mode != M_LIST) return;
    if (c == EV_PRESSED) r->row_lp = 0;
    else if (c == EV_LONG_PRESSED) {
        r->row_lp = 1; r->slot = w->slot; r->mode = M_SHEET; lv_label_set_text(r->sheet_t, r->ix.doc[w->slot].title); lv_obj_clear_flag(r->sheet, FL_HIDDEN); motor_once(1, 1);
    } else if (c == EV_CLICKED && !r->row_lp) r->want_open = w->slot;                     /* opened by the timer, outside the row's own event */
}
static void sheet_close(Reader *r) { r->mode = M_LIST; lv_obj_add_flag(r->sheet, FL_HIDDEN); }
static void on_keep(lv_event_t *e) { if (lv_event_get_code(e) == EV_CLICKED) sheet_close((Reader *)lv_event_get_user_data(e)); }
static void on_delete(lv_event_t *e) {
    Reader *r = (Reader *)lv_event_get_user_data(e); if (lv_event_get_code(e) != EV_CLICKED || r->mode != M_SHEET) return;
    r->st.st[r->slot].flags = ST_DELETED; state_save(r); r->clean_slot = 0; r->clean_chunk = 0; r->rebuild = 1; sheet_close(r);
}
static void space_show(Reader *r);
static void list_build(Reader *r) {
    u32 i, k, best, y = 4, done = 0; lv_obj_t *c; char t[40], *o;
    r->sp[0] = 0; lv_obj_clean(r->box); lv_obj_scroll_to_y(r->box, 0, 0); r->rebuild = 0;
    for (k = 0; k < RD_DOCS; k++) {
        best = RD_DOCS; for (i = 0; i < RD_DOCS; i++) if (!(done & (1u << i)) && doc_live(r, i) && (best == RD_DOCS || doc_rank(r, i) > doc_rank(r, best))) best = i;
        if (best == RD_DOCS) break;
        done |= 1u << best; r->row[k].r = r; r->row[k].slot = best;
        c = mk_box(r->box, 4, (i32)y, 248, 96, 22, C_CARD); lv_obj_add_event_cb(c, on_row, 0, &r->row[k]);
        mk_text(c, 14, 8, 220, FT_SMALL, C_WHITE, ALIGN_LEFT, r->ix.doc[best].title);
        i = r->st.st[best].page; o = putn(t, r->ix.doc[best].pages, 1); o = put(o, r->ix.doc[best].pages == 1u ? " page" : " pages"); if (i) { o = put(o, ", at "); putn(o, i + 1u, 1); }
        mk_text(c, 14, 66, 220, ROBOTO_MEDIUM(10), C_MUTED, ALIGN_LEFT, t);
        y += 102u;
    }
    if (!k) { mk_text(r->box, 16, 40, 224, FT_SMALL, C_MUTED, ALIGN_CENTER, "Nothing here yet.\n\nOn your phone, share a file to Fit3 Reader."); y = 220; }
    for (i = 0; i < 3u; i++) r->sp[i] = mk_text(r->box, 18, (i32)(y + (i ? 30u + i * 24u : 6u)), 224, ROBOTO_MEDIUM(10), C_MUTED, ALIGN_LEFT, "");
    c = mk_box(r->box, 0, (i32)y + 102, 10, 40, 0, C_BLACK); lv_obj_clear_flag(c, FL_CLICKABLE);                          /* room below the last row */
    space_show(r);
}

/* ---- storage: what Reader's documents take, and everything else on /user. Read-only calls that Fit3-Workbench's Space probe makes, behind its check that this is the firmware they belong to ---- */
#ifndef FW_WORD
#define FW_WORD(a) (*(volatile u32 *)(a))
#endif
#define fs_free(p) F(0x2c29b792, long long, (const char *))(p)
#define fs_total(p) F(0x2c29b858, long long, (const char *))(p)
static int fs_known(void) {
    return FW_WORD(0x2c29b790u) == 0x4601bfa3u && FW_WORD(0x2c29b794u) == 0xf7ff2000u && FW_WORD(0x2c29b858u) == 0x20004601u && FW_WORD(0x2c29b85cu) == 0xbf9ef7ffu
        && (FW_WORD(0x2c2a32d8u) >> 16) == 0xb570u && (FW_WORD(0x2c2a32dcu) & 0xffffu) == 0x4604u;
}
static int space(u32 *avail, u32 *total) {
    long long f, t; if (!fs_known()) return 0;
    f = fs_free("/user"); t = fs_total("/user"); if (f < 0 || t < 1000 || f > t || t > 0xffffffffll) return 0;
    *avail = (u32)f; *total = (u32)t; return 1;
}
static char *put_mb(char *o, u32 n) { n = (n + 50000u) / 100000u; o = putn(o, n / 10u, 1); o = put(o, "."); o = putn(o, n % 10u, 1); return put(o, " MB"); }
static void space_show(Reader *r) {
    char t[64], *o; u32 i, f, all, docs = 0; if (!r->sp[0]) return;
    for (i = 0; i < RD_DOCS; i++) if (doc_live(r, i)) docs += r->ix.doc[i].bytes;
    o = put(t, "Documents "); o = put_mb(o, docs);
    if (space(&f, &all)) {
        o = put(o, "\nOther "); o = put_mb(o, all - f > docs ? all - f - docs : 0); lv_label_set_text(r->sp[0], t);
        o = put(t, "Free "); o = put_mb(o, f); o = put(o, " ("); o = putn(o, (all - f) / (all / 100u), 1); put(o, "% used)"); lv_label_set_text(r->sp[1], t);
    } else { lv_label_set_text(r->sp[0], t); lv_label_set_text(r->sp[1], ""); }
    t[0] = 0; if (r->ix.magic && r->clean_slot < RD_DOCS) { o = put(t, "Looking for leftovers "); o = putn(o, r->clean_slot * 5u, 1); put(o, "%"); }
    else if (r->freed) { o = put(t, "Freed "); put_mb(o, r->freed); }
    lv_label_set_text(r->sp[2], t);
}

/* ---- cleaning: empties the chunk files a document that is gone left behind. Every possible file of a slot is tried once, whatever the index says was used:
 * a transfer that broke may have been forgotten since, and the files outlive removing the app. ---- */
static void clean_tick(Reader *r) {
    u32 s, n = 0, t0 = lv_tick_get(), was = r->clean_slot; const Doc *d; DocState *t; char path[28]; i32 fd, k; int a; u32 f0, f1, all;
    if (was >= RD_DOCS) return;
    while (r->clean_slot < RD_DOCS) {
        s = r->clean_slot; d = &r->ix.doc[s]; t = &r->st.st[s];
        if ((t->flags & ST_SWEPT) || (d->flags & DOC_BUSY)) { r->clean_slot++; r->clean_chunk = 0; continue; }
        if (!(t->flags & ST_DELETED) && d->pages && r->clean_chunk < d->chunks) r->clean_chunk = d->chunks;
        if (r->clean_chunk >= RD_CHUNKS) { t->flags |= ST_CLEANED | ST_SWEPT; r->dirty = 1; r->clean_slot++; r->clean_chunk = 0; continue; }
        if (n >= 16u || lv_tick_get() - t0 > 15u) break;              /* the rest at the next tick */
        rd_chunk_path(path, s, r->clean_chunk); fd = f_open(path, "r"); n++;
        if (fd >= 0) {
            u8 b; k = f_read(fd, &b, 1); f_close(fd); n += 3u;
            if (k == 1) {                                             /* the phone says in the index which slot it writes before it writes: look again right before emptying a file */
                if (!blob_load(RD_INDEX, &r->probe, sizeof r->probe) || r->probe.crc != r->ix.crc || !index_ok(&r->probe)) { r->t_hold = t0; r->hold_clean = 1; break; }
                a = space(&f0, &all); fd = f_open(path, "w"); if (fd >= 0) f_close(fd);
                if (a && space(&f1, &all) && f1 > f0) r->freed += f1 - f0;
                r->clean_chunk++; break;
            }
        }
        r->clean_chunk++;
    }
    if (r->clean_slot >= RD_DOCS && r->dirty) state_save(r);          /* once, after the last slot */
    if (r->clean_slot != was) space_show(r);
}
static void index_poll(Reader *r) {
    if (!blob_load(RD_INDEX, &r->probe, sizeof r->probe) || (r->probe.magic == r->ix.magic && r->probe.crc == r->ix.crc) || !index_ok(&r->probe)) return;
    mcopy(&r->ix, &r->probe, sizeof r->ix); state_match(r); if (r->ix.clock > r->st.clock) r->st.clock = r->ix.clock;
    r->clean_slot = r->clean_chunk = 0; r->rebuild = 1;
}
static void on_tick(lv_timer_t *tm) {
    Reader *r = (Reader *)timer_user_data(tm); u32 now = lv_tick_get();
    if (r->mode == M_READ) {
        if (r->hold) hold_tick(r);
        if (r->want != NONE) { u32 p = r->want; r->want = NONE; page_show(r, p); }
        if (now - r->t_touch < RD_AWAKE_MS && now - r->t_poll >= 1000u) { r->t_poll = now; keep_screen_on(); }
        return;
    }
    if (r->mode != M_LIST) return;
    if (r->want_open != NONE) { u32 s = r->want_open; r->want_open = NONE; read_open(r, s); return; }
    if (now - r->t_poll >= 3000u) { r->t_poll = now; index_poll(r); }                     /* something new from the phone? */
    if (r->rebuild) { list_build(r); return; }
    if (r->hold_clean) { if (now - r->t_hold < 3500u) return; r->hold_clean = 0; }        /* the index is changing: index_poll comes first */
    if (r->ix.magic) clean_tick(r);
}

/* ---- the app ---- */
static lv_obj_t *mk_ctl(Reader *r, u32 i, const char *t) {
    lv_obj_t *b = mk_box(r->bar, 2 + (i32)i * 64, 0, 60, 54, 27, C_CARD); mk_text(b, 0, 13, 60, FT_BTN, C_WHITE, ALIGN_CENTER, t); lv_obj_add_event_cb(b, on_btn, 0, r); return b;
}
static void *create(lv_obj_t *root) {
    Reader *r = (Reader *)app_malloc(sizeof(Reader)); lv_obj_t *b;
    if (!r) return 0;
    fill8(r, 0, sizeof(Reader)); r->want = r->want_open = r->jump = NONE;
    (void)mkdir_p(RD_DIR);                                            /* the phone cannot create it */
    if (!blob_load(RD_STATE, &r->st, sizeof r->st) || r->st.magic != MAGIC_STATE || rd_crc(&r->st, sizeof r->st) != r->st.crc) fill8(&r->st, 0, sizeof r->st);
    r->t_poll = lv_tick_get(); index_poll(r);
    mk_text(root, 0, 10, SCREEN_W, FT_SMALL, C_MUTED, ALIGN_CENTER, "Reader " RD_VERSION);
    r->box = lv_obj_create(root); lv_obj_set_pos(r->box, 0, 44); lv_obj_set_size(r->box, SCREEN_W, SCREEN_H - 44);
    set_bg_opa(r->box, 0); set_border_width(r->box, 0); set_radius(r->box, 0); set_pad_all(r->box, 0); lv_obj_set_scrollbar_mode(r->box, 0);
    r->sheet = mk_box(root, 0, 0, SCREEN_W, SCREEN_H, 0, C_BLACK);
    r->sheet_t = mk_text(r->sheet, 16, 90, 224, FT_SMALL, C_WHITE, ALIGN_CENTER, "-");
    b = mk_pill(r->sheet, 16, 230, 224, "Delete", 0, on_delete, r); set_bg_color(b, C_WARN);
    b = mk_pill(r->sheet, 16, 296, 224, "Keep", 0, on_keep, r); set_bg_color(b, C_CARD);
    lv_obj_add_flag(r->sheet, FL_HIDDEN);
    r->page = mk_box(root, 0, 0, SCREEN_W, SCREEN_H, 0, C_BLACK);
    r->image = lv_img_create(r->page); lv_obj_set_pos(r->image, 0, 0); lv_obj_add_flag(r->image, FL_CLICKABLE | FL_GESTURE_BUBBLE); lv_obj_clear_flag(r->image, FL_SCROLLABLE);
    lv_obj_add_event_cb(r->image, on_image, 0, r);
    r->msg = mk_text(r->page, 0, 185, SCREEN_W, FT_SMALL, C_WHITE, ALIGN_CENTER, "-");
    r->pill = mk_box(r->page, 8, 6, 240, 48, 24, C_CARD); lv_obj_clear_flag(r->pill, FL_GESTURE_BUBBLE | FL_SCROLLABLE); lv_obj_add_event_cb(r->pill, on_pill, 0, r);
    r->pos = mk_text(r->pill, 0, 12, 240, FT_SMALL, C_WHITE, ALIGN_CENTER, "-");
    r->bar = mk_box(r->page, 0, 336, SCREEN_W, 60, 0, C_BLACK); set_bg_opa(r->bar, 0);
    r->btn[0] = mk_ctl(r, 0, "<"); r->btn[1] = mk_ctl(r, 1, "-"); r->btn[2] = mk_ctl(r, 2, "+"); r->btn[3] = mk_ctl(r, 3, ">");
    lv_obj_add_flag(r->page, FL_HIDDEN);
    list_build(r); r->timer = lv_timer_create(on_tick, 60, r); return r;
}
static int back(void *state) {
    Reader *r = (Reader *)state; if (!r) return 0;
    if (r->mode == M_READ) { read_close(r); return 1; }
    if (r->mode == M_SHEET) { sheet_close(r); return 1; }
    return 0;
}
static void destroy(void *state) {
    Reader *r = (Reader *)state; if (!r) return;
    if (r->timer) lv_timer_del(r->timer);
    if (r->dirty) state_save(r);
    page_free(r); if (r->frame) app_free(r->frame);
    app_free(r);
}
APP_EXPORT(reader, "Reader", 0, create, back, destroy)
