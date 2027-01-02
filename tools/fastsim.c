/*
 * Fast Classic-mode (Dana) explorer for Ice Puzzle boards.
 * A line-for-line port of tools/boardsim.py's Sim (puppet rules), which mirrors
 * IceEngine.java and Puppets.java. Used by tools/generate.py and difficulty
 * analysis, where the Python solver is too slow.
 *
 * Build:  gcc -O3 -march=native -o tools/fastsim tools/fastsim.c
 * Use:    tools/fastsim [max_states] [-s] < board.txt   (-s: quick mode, out to the solution length only)
 * Output: one line of key=value metrics (see the end of main).
 *
 * If you change the rules, change IceEngine.java, boardsim.py and this file,
 * then run tools/check_fastsim.py to confirm they still agree.
 */
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define MAXW 32
#define MAXH 16
#define MAXN (MAXW * MAXH)
#define WORDS ((MAXN + 63) / 64)
#define DOWN 2

typedef struct { uint64_t w[WORDS]; } Bits;

static int W, H, N;
static Bits walls;

static inline int has(const Bits *b, int i) { return (b->w[i >> 6] >> (i & 63)) & 1; }
static inline void set(Bits *b, int i) { b->w[i >> 6] |= 1ULL << (i & 63); }
static inline void clr(Bits *b, int i) { b->w[i >> 6] &= ~(1ULL << (i & 63)); }
static inline int idx(int x, int y) { return y * W + x; }
static inline int inside(int x, int y) { return x >= 0 && x < W && y >= 0 && y < H; }

/* ---------------- simulation state (one action at a time) ---------------- */
typedef struct {
    int px, py;
    Bits ice, fl;
    int8_t motion[MAXN]; /* 0 none, -1/+1 sliding, DOWN falling */
    Bits moving, dirty;
    int failed;
    int last; /* 1 walk, 2 push, 3 climb */
} Sim;

static inline int is_air(Sim *s, int x, int y) {
    if (!inside(x, y)) return 0;
    int i = idx(x, y);
    return !has(&walls, i) && !has(&s->ice, i) && !has(&s->fl, i);
}
static inline int solid(Sim *s, int x, int y) {
    if (!inside(x, y)) return 1;
    int i = idx(x, y);
    return has(&walls, i) || has(&s->ice, i);
}
static inline int occupied(Sim *s, int x, int y) { return x == s->px && y == s->py; } /* Dana is 1 tall */

static int frozen(Sim *s, int sx, int sy) {
    int qx[MAXN], qy[MAXN], head = 0, tail = 0;
    Bits seen; memset(&seen, 0, sizeof seen);
    qx[tail] = sx; qy[tail] = sy; tail++; set(&seen, idx(sx, sy));
    int nseen = 1;
    while (head < tail) {
        int x = qx[head], y = qy[head]; head++;
        for (int k = -1; k <= 1; k += 2) {
            int nx = x + k, ny = y;
            if (!inside(nx, ny)) return 1;
            int ni = idx(nx, ny);
            if (has(&s->ice, ni)) {
                if (!has(&s->moving, ni) && nseen < 256 && !has(&seen, ni)) {
                    set(&seen, ni); nseen++;
                    qx[tail] = nx; qy[tail] = ny; tail++;
                }
            } else if (has(&walls, ni)) {
                return 1;
            }
        }
    }
    return 0;
}

static inline void mark(Sim *s, int x, int y) {
    if (inside(x, y + 1)) set(&s->dirty, idx(x, y + 1));
    if (inside(x - 1, y)) set(&s->dirty, idx(x - 1, y));
    if (inside(x + 1, y)) set(&s->dirty, idx(x + 1, y));
}
static inline void unmove(Sim *s, int i) { clr(&s->moving, i); s->motion[i] = 0; }
static void move(Sim *s, int ax, int ay, int bx, int by, int motion) {
    int a = idx(ax, ay), b = idx(bx, by);
    clr(&s->ice, a); set(&s->ice, b);
    unmove(s, a);
    set(&s->moving, b); s->motion[b] = (int8_t)motion;
    mark(s, ax, ay);
}
static void extinguish(Sim *s, int ix, int iy, int fx, int fy) {
    clr(&s->fl, idx(fx, fy)); clr(&s->ice, idx(ix, iy));
    unmove(s, idx(ix, iy));
    mark(s, ix, iy); mark(s, fx, fy);
}

/* returns destination index or -1 */
static int update(Sim *s, int pos) {
    int x = pos % W, y = pos / W;
    if (!has(&s->ice, pos)) { unmove(s, pos); return -1; }
    int motion = has(&s->moving, pos) ? s->motion[pos] : 0;
    int ismoving = has(&s->moving, pos);
    int bx = x, by = y - 1;
    if (inside(bx, by) && has(&s->fl, idx(bx, by))) { extinguish(s, x, y, bx, by); return -1; }
    if (is_air(s, bx, by)) {
        if (ismoving || !frozen(s, x, y)) {
            if (occupied(s, bx, by)) { s->failed = 1; return -1; }
            move(s, x, y, bx, by, DOWN);
            return idx(bx, by);
        }
        return -1;
    }
    if (ismoving && motion == DOWN) { unmove(s, pos); return -1; }
    if (!ismoving) return -1;
    int nx = x + motion, ny = y;
    if (inside(nx, ny) && has(&s->fl, idx(nx, ny))) { extinguish(s, x, y, nx, ny); return -1; }
    if (is_air(s, nx, ny) && !occupied(s, nx, ny)) { move(s, x, y, nx, ny, motion); return idx(nx, ny); }
    unmove(s, pos);
    return -1;
}

static int work[MAXN * 8];
static void step(Sim *s) {
    int n = 0;
    for (int i = 0; i < N; i++) /* moving + dirty-not-moving, in (y, x) order = index order */
        if (has(&s->moving, i) || has(&s->dirty, i)) work[n++] = i;
    memset(&s->dirty, 0, sizeof s->dirty);
    Bits arrived; memset(&arrived, 0, sizeof arrived);
    for (int k = 0; k < n; k++) {
        int pos = work[k];
        if (has(&arrived, pos)) continue;
        int dest = update(s, pos);
        if (dest >= 0) {
            set(&arrived, dest);
            int x = pos % W, y = pos / W;
            if (inside(x, y + 1)) {
                int above = idx(x, y + 1);
                if (!has(&arrived, above) && has(&s->ice, above) && n < MAXN * 8) work[n++] = above;
            }
        }
    }
}

static int any(const Bits *b) { for (int i = 0; i < WORDS; i++) if (b->w[i]) return 1; return 0; }

static int player_gravity(Sim *s) {
    int x = s->px, y = s->py;
    while (!solid(s, x, y - 1)) {
        if (inside(x, y - 1) && has(&s->fl, idx(x, y - 1))) return 0;
        y--;
    }
    s->py = y;
    return 1;
}

static int settle(Sim *s) {
    for (int t = 0; t < 1000; t++) {
        if (s->failed) return 0;
        if (!any(&s->moving) && !any(&s->dirty)) return player_gravity(s);
        step(s);
    }
    return 0;
}

static int push(Sim *s, int d) {
    int tx = s->px + d, ty = s->py;
    if (!inside(tx, ty)) return 0;
    int t = idx(tx, ty);
    if (!has(&s->ice, t) || has(&s->moving, t) || frozen(s, tx, ty)) return 0;
    if (is_air(s, tx, ty - 1)) return 0;
    int nx = s->px + 2 * d, ny = s->py;
    if (inside(nx, ny) && has(&s->fl, idx(nx, ny))) extinguish(s, tx, ty, nx, ny);
    else if (is_air(s, nx, ny) && !occupied(s, nx, ny)) { set(&s->moving, t); s->motion[t] = (int8_t)d; }
    else return 0;
    return settle(s);
}

static int puppet_move(Sim *s, int d) {
    int x = s->px, y = s->py, tx = x + d, ty = y;
    if (inside(tx, ty) && has(&s->ice, idx(tx, ty))) {
        Sim snap = *s;
        if (push(s, d)) { s->last = 2; return 1; }
        *s = snap;
        s->failed = 0;
    }
    if (is_air(s, tx, ty)) { s->px = tx; s->last = 1; return player_gravity(s); }
    if (inside(tx, ty) && has(&s->fl, idx(tx, ty))) return 0;
    if (solid(s, tx, ty) && inside(tx, ty) && is_air(s, x, y + 1) && is_air(s, x + d, y + 1)) {
        s->px = tx; s->py = y + 1; s->last = 3; return 1;
    }
    return 0;
}

static int wand(Sim *s, int d) {
    int tx = s->px + d, ty = s->py - 1;
    if (inside(tx, ty) && has(&s->ice, idx(tx, ty))) {
        int t = idx(tx, ty);
        if (has(&s->moving, t)) return 0;
        clr(&s->ice, t); mark(s, tx, ty);
    } else if (is_air(s, tx, ty) && !occupied(s, tx, ty)) {
        set(&s->ice, idx(tx, ty)); set(&s->dirty, idx(tx, ty));
    } else return 0;
    return settle(s);
}

/* ---------------- state graph ---------------- */
typedef struct { uint16_t p; Bits ice, fl; } State;

static State *states; static int nstates, capstates;
static int *hashtab; static uint64_t hashcap;
static int *edge_to; static int8_t *edge_kind; static int *edge_start; /* CSR, 4 actions max */

static uint64_t hstate(const State *s) {
    uint64_t h = 1469598103934665603ULL ^ s->p;
    for (int i = 0; i < WORDS; i++) { h ^= s->ice.w[i] + 0x9e3779b97f4a7c15ULL; h *= 1099511628211ULL; h ^= s->fl.w[i] * 31; h *= 1099511628211ULL; }
    return h;
}
static int find_or_add(const State *s, int *added) {
    uint64_t h = hstate(s) & (hashcap - 1);
    while (hashtab[h] >= 0) {
        State *o = &states[hashtab[h]];
        if (o->p == s->p && !memcmp(&o->ice, &s->ice, sizeof(Bits)) && !memcmp(&o->fl, &s->fl, sizeof(Bits))) { *added = 0; return hashtab[h]; }
        h = (h + 1) & (hashcap - 1);
    }
    if (nstates >= capstates) return -1;
    states[nstates] = *s; hashtab[h] = nstates; *added = 1;
    return nstates++;
}

/*
 * Fallback for boards too big to explore completely: explore only out to the
 * solution length. Gives par, hay (positions within that many moves), ways
 * (number of shortest solutions, counted forwards) and one solution's makeup.
 * Traps can't be measured this way, so dead/early/pressure are reported as -1.
 */
static int shallow(int cap, State st0) {
    nstates = 0;
    memset(hashtab, 0xff, sizeof(int) * hashcap);
    int *depth = malloc(sizeof(int) * (size_t)capstates);
    int *parent = malloc(sizeof(int) * (size_t)capstates);
    int8_t *pkind = malloc((size_t)capstates);
    double *cnt = malloc(sizeof(double) * (size_t)capstates);
    int added;
    find_or_add(&st0, &added);
    depth[0] = 0; parent[0] = -1; pkind[0] = 0; cnt[0] = 1;
    int par = -1; double ways = 0; int goal = -1;
    for (int cur = 0; cur < nstates; cur++) {
        if (par >= 0 && depth[cur] >= par) break;
        State st = states[cur];
        if (!any(&st.fl)) continue;
        for (int a = 0; a < 4; a++) {
            Sim s; memset(&s, 0, sizeof s);
            s.px = st.p % W; s.py = st.p / W; s.ice = st.ice; s.fl = st.fl;
            int d = (a & 1) ? 1 : -1, ok, kind;
            if (a < 2) { ok = puppet_move(&s, d); kind = s.last; } else { ok = wand(&s, d); kind = 4; }
            if (!ok) continue;
            State nx = { (uint16_t)idx(s.px, s.py), s.ice, s.fl };
            if (nx.p == st.p && !memcmp(&nx.ice, &st.ice, sizeof(Bits)) && !memcmp(&nx.fl, &st.fl, sizeof(Bits))) continue;
            int j = find_or_add(&nx, &added);
            if (j < 0) { printf("error=too_many_states states=%d\n", nstates); return 0; }
            if (added) { depth[j] = depth[cur] + 1; parent[j] = cur; pkind[j] = (int8_t)kind; cnt[j] = 0; }
            if (depth[j] == depth[cur] + 1) cnt[j] += cnt[cur];
            if (!any(&nx.fl) && depth[j] == depth[cur] + 1) {
                if (par < 0) { par = depth[j]; goal = j; }
            }
        }
    }
    if (par < 0) { printf("error=too_many_states states=%d\n", nstates); return 0; }
    int hay = 0;
    for (int i = 0; i < nstates; i++) {
        if (depth[i] <= par) hay++;
        if (depth[i] == par && !any(&states[i].fl)) ways += cnt[i];
    }
    /* walk the found solution backwards */
    int kinds[4096], nk = 0, u = goal;
    while (parent[u] >= 0 && nk < 4096) { kinds[nk++] = u; u = parent[u]; }
    int walks = 0, pushes = 0, climbs = 0, casts = 0, setup = 0, firstflame = 0;
    int nfl0 = 0; for (int i = 0; i < WORDS; i++) nfl0 += __builtin_popcountll(states[0].fl.w[i]);
    char path[4096]; int pl = 0; path[0] = 0;
    for (int k = nk - 1; k >= 0; k--) {
        int v = kinds[k], kd = pkind[v], pu = parent[v];
        if (kd == 1) walks++; else if (kd == 2) pushes++; else if (kd == 3) climbs++; else casts++;
        if (!firstflame && (kd == 2 || kd == 4)) setup++;
        int nfl = 0; for (int i = 0; i < WORDS; i++) nfl += __builtin_popcountll(states[v].fl.w[i]);
        if (nfl < nfl0) firstflame = 1;
        int vx = states[v].p % W, ux = states[pu].p % W;
        if (pl < 4000) pl += snprintf(path + pl, sizeof path - pl, "%s%c%s", pl ? "," : "", "?wpck"[kd],
                                      kd == 4 ? "" : (vx > ux ? ">" : vx < ux ? "<" : "^"));
    }
    printf("hay=%d unstable=0 solvable=1 par=%d states=%d dead=-1 early=-1 pressure=-1 ways=%.0f walks=%d pushes=%d climbs=%d casts=%d setup=%d shallow=1 path=%s\n",
           hay, par, nstates, ways > 1e9 ? 1e9 : ways, walks, pushes, climbs, casts, setup, path);
    return 0;
}

int main(int argc, char **argv) {
    int cap = argc > 1 ? atoi(argv[1]) : 2000000;
    int shallow_only = argc > 2 && !strcmp(argv[2], "-s"); /* skip the full exploration */
    char line[512], rows[MAXH][MAXW + 2]; int nr = 0;
    while (fgets(line, sizeof line, stdin)) {
        if (!strncmp(line, "title:", 6) || !strncmp(line, "hint:", 5) || !strncmp(line, "par:", 4)) continue;
        int L = (int)strcspn(line, "\r\n"); line[L] = 0;
        if (L == 0) continue;
        if (nr >= MAXH || L > MAXW) { printf("error=too_big\n"); return 0; }
        strcpy(rows[nr++], line);
    }
    H = nr; W = 0;
    for (int r = 0; r < nr; r++) if ((int)strlen(rows[r]) > W) W = (int)strlen(rows[r]);
    N = W * H;
    Sim s0; memset(&s0, 0, sizeof s0); memset(&walls, 0, sizeof walls);
    int havep = 0;
    for (int r = 0; r < nr; r++) {
        int y = H - 1 - r;
        for (int x = 0; x < W; x++) {
            char c = x < (int)strlen(rows[r]) ? rows[r][x] : '.';
            int i = idx(x, y);
            if (c == '#') set(&walls, i);
            else if (c == 'I') set(&s0.ice, i);
            else if (c == 'F') set(&s0.fl, i);
            else if (c == 'P') { s0.px = x; s0.py = y; havep = 1; }
        }
    }
    /* The game lets unsupported starting ice fall as soon as a board is built. */
    Bits ice_before = s0.ice;
    s0.dirty = s0.ice;
    if (!havep || !settle(&s0)) { printf("error=bad_start\n"); return 0; }
    int unstable = memcmp(&ice_before, &s0.ice, sizeof(Bits)) != 0;

    capstates = cap;
    states = malloc(sizeof(State) * (size_t)capstates);
    hashcap = 1; while (hashcap < (uint64_t)capstates * 2) hashcap <<= 1;
    hashtab = malloc(sizeof(int) * hashcap); memset(hashtab, 0xff, sizeof(int) * hashcap);
    edge_to = malloc(sizeof(int) * (size_t)capstates * 4);
    edge_kind = malloc((size_t)capstates * 4);
    edge_start = malloc(sizeof(int) * ((size_t)capstates + 1));
    int *depth = malloc(sizeof(int) * (size_t)capstates);

    State st0 = { (uint16_t)idx(s0.px, s0.py), s0.ice, s0.fl };
    if (shallow_only) return shallow(cap, st0);
    int added; find_or_add(&st0, &added); depth[0] = 0;
    int nedges = 0, overflow = 0;
    for (int cur = 0; cur < nstates; cur++) {
        edge_start[cur] = nedges;
        State st = states[cur];
        if (!any(&st.fl)) continue;
        for (int a = 0; a < 4; a++) {
            Sim s; memset(&s, 0, sizeof s);
            s.px = st.p % W; s.py = st.p / W; s.ice = st.ice; s.fl = st.fl;
            int d = (a & 1) ? 1 : -1, ok, kind;
            if (a < 2) { ok = puppet_move(&s, d); kind = s.last; } else { ok = wand(&s, d); kind = 4; }
            if (!ok) continue;
            State nx = { (uint16_t)idx(s.px, s.py), s.ice, s.fl };
            if (nx.p == st.p && !memcmp(&nx.ice, &st.ice, sizeof(Bits)) && !memcmp(&nx.fl, &st.fl, sizeof(Bits))) continue;
            int j = find_or_add(&nx, &added);
            if (j < 0) { overflow = 1; break; }
            if (added) depth[j] = depth[cur] + 1;
            edge_to[nedges] = j; edge_kind[nedges] = (int8_t)kind; nedges++;
        }
        if (overflow) break;
    }
    if (overflow) return shallow(cap, st0);
    edge_start[nstates] = nedges;

    /* reverse edges -> distance to goal */
    int *rcount = calloc((size_t)nstates + 1, sizeof(int));
    for (int e = 0; e < nedges; e++) rcount[edge_to[e] + 1]++;
    for (int i = 0; i < nstates; i++) rcount[i + 1] += rcount[i];
    int *rfrom = malloc(sizeof(int) * (size_t)(nedges + 1)), *rfill = calloc((size_t)nstates, sizeof(int));
    for (int u = 0; u < nstates; u++)
        for (int e = edge_start[u]; e < edge_start[u + 1]; e++) { int v = edge_to[e]; rfrom[rcount[v] + rfill[v]++] = u; }
    int *togoal = malloc(sizeof(int) * (size_t)nstates); for (int i = 0; i < nstates; i++) togoal[i] = -1;
    int *q = malloc(sizeof(int) * (size_t)nstates), qh = 0, qt = 0;
    for (int i = 0; i < nstates; i++) if (!any(&states[i].fl)) { togoal[i] = 0; q[qt++] = i; }
    while (qh < qt) { int v = q[qh++]; for (int k = rcount[v]; k < rcount[v + 1]; k++) { int u = rfrom[k]; if (togoal[u] < 0) { togoal[u] = togoal[v] + 1; q[qt++] = u; } } }
    if (togoal[0] < 0) { printf("solvable=0 states=%d\n", nstates); return 0; }

    int alive = 0, early = 0, earlydead = 0, hay = 0;
    for (int i = 0; i < nstates; i++) {
        if (togoal[i] >= 0) alive++;
        if (depth[i] <= 4) { early++; if (togoal[i] < 0) earlydead++; }
        if (depth[i] <= togoal[0]) hay++; /* positions reachable within the solution length */
    }

    /* number of shortest solutions (capped), DP in order of togoal */
    double *ways = calloc((size_t)nstates, sizeof(double));
    int *order = malloc(sizeof(int) * (size_t)nstates), no = 0;
    for (int i = 0; i < qt; i++) order[no++] = q[i]; /* q is BFS order from goals: increasing togoal */
    for (int k = 0; k < no; k++) {
        int u = order[k];
        if (togoal[u] == 0) { ways[u] = 1; continue; }
        double t = 0; int lastv = -1;
        for (int e = edge_start[u]; e < edge_start[u + 1]; e++) { int v = edge_to[e]; if (v != lastv && togoal[v] == togoal[u] - 1) t += ways[v]; lastv = v; }
        ways[u] = t > 1e9 ? 1e9 : t;
    }

    /* walk one shortest solution: pressure, walk share, setup */
    double pressure = 0; int walks = 0, pushes = 0, climbs = 0, casts = 0, setup = 0, firstflame = 0;
    int nfl0 = 0; for (int i = 0; i < WORDS; i++) nfl0 += __builtin_popcountll(states[0].fl.w[i]);
    char path[4096]; int pl = 0; path[0] = 0;
    int u = 0;
    while (togoal[u] > 0) {
        int outn = edge_start[u + 1] - edge_start[u], dead = 0, pick = -1;
        for (int e = edge_start[u]; e < edge_start[u + 1]; e++) {
            if (togoal[edge_to[e]] < 0) dead++;
            if (pick < 0 && togoal[edge_to[e]] == togoal[u] - 1) pick = e;
        }
        if (outn) pressure += (double)dead / outn;
        int k = edge_kind[pick];
        if (k == 1) walks++; else if (k == 2) pushes++; else if (k == 3) climbs++; else casts++;
        if (!firstflame && (k == 2 || k == 4)) setup++;
        int v = edge_to[pick];
        int nfl = 0; for (int i = 0; i < WORDS; i++) nfl += __builtin_popcountll(states[v].fl.w[i]);
        if (nfl < nfl0) firstflame = 1;
        int vx = states[v].p % W, ux = states[u].p % W;
        const char *dir = (k == 4) ? ((pick - edge_start[u]) >= 0 ? "" : "") : "";
        (void)dir;
        if (pl < 4000) pl += snprintf(path + pl, sizeof path - pl, "%s%c%s", pl ? "," : "",
                                      "?wpck"[k], (k == 4) ? "" : (vx > ux ? ">" : vx < ux ? "<" : "^"));
        u = v;
    }
    printf("hay=%d unstable=%d ", hay, unstable);
    printf("solvable=1 par=%d states=%d dead=%.4f early=%.4f pressure=%.3f ways=%.0f walks=%d pushes=%d climbs=%d casts=%d setup=%d path=%s\n",
           togoal[0], nstates, 1.0 - (double)alive / nstates, early ? (double)earlydead / early : 0.0,
           pressure, ways[0], walks, pushes, climbs, casts, setup, path);
    return 0;
}
