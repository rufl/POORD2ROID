// Dimensity / Big.LITTLE 拓扑感知线程绑核与 timer slack 控制。
// Topology-aware Big.LITTLE CPU affinity and timer-slack control (Android).
#pragma once
#ifdef __ANDROID__
#include <pthread.h>
#include <sched.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/resource.h>
#include <unistd.h>
#include <stdatomic.h>

typedef struct dm_cpu_topology {
    int initialized;
    int heterogeneous;
    int cpu_count;
    cpu_set_t big_set;
    cpu_set_t big_cool_set;
    cpu_set_t little_set;
    unsigned big_mask;
    unsigned big_cool_mask;
    unsigned little_mask;
} dm_cpu_topology;

static dm_cpu_topology dm_cpu_topo;
static pthread_once_t dm_cpu_topo_once = PTHREAD_ONCE_INIT;
static _Atomic int dm_cpu_thermal_moderate;

static void dm_cpu_topo_discover(void) {
    CPU_ZERO(&dm_cpu_topo.big_set);
    CPU_ZERO(&dm_cpu_topo.big_cool_set);
    CPU_ZERO(&dm_cpu_topo.little_set);
    long freqs[32];
    int count = 0;
    long min_f = 0, max_f = 0;
    for (int i = 0; i < 32; ++i) {
        char path[128];
        snprintf(path, sizeof path, "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", i);
        FILE *f = fopen(path, "r");
        if (!f) {
            if (i >= 4) break;
            freqs[i] = 0;
            continue;
        }
        long khz = 0;
        if (fscanf(f, "%ld", &khz) != 1) khz = 0;
        fclose(f);
        freqs[i] = khz;
        if (khz > 0) {
            count = i + 1;
            if (!min_f || khz < min_f) min_f = khz;
            if (khz > max_f) max_f = khz;
        }
    }
    dm_cpu_topo.cpu_count = count;
    dm_cpu_topo.initialized = 1;
    if (count >= 4 && max_f > min_f && min_f > 0) {
        dm_cpu_topo.heterogeneous = 1;
        int cool_count = 0;
        for (int i = 0; i < count; ++i) {
            if (freqs[i] <= 0) continue;
            if (freqs[i] > min_f) {
                CPU_SET(i, &dm_cpu_topo.big_set);
                dm_cpu_topo.big_mask |= (1u << i);
                if (freqs[i] < max_f) {
                    CPU_SET(i, &dm_cpu_topo.big_cool_set);
                    dm_cpu_topo.big_cool_mask |= (1u << i);
                    cool_count++;
                }
            } else {
                CPU_SET(i, &dm_cpu_topo.little_set);
                dm_cpu_topo.little_mask |= (1u << i);
            }
        }
        if (!cool_count) {
            dm_cpu_topo.big_cool_set = dm_cpu_topo.big_set;
            dm_cpu_topo.big_cool_mask = dm_cpu_topo.big_mask;
        }
        fprintf(stderr, "[dm] [cpu-topo] cpus=%d min_khz=%ld max_khz=%ld big=%#x cool=%#x little=%#x\n",
                count, min_f, max_f, dm_cpu_topo.big_mask, dm_cpu_topo.big_cool_mask, dm_cpu_topo.little_mask);
    }
}

static inline int dm_cpu_affinity_enabled(void) {
    static int enabled = -1;
    if (enabled < 0) {
        const char *env = getenv("DM_CPU_AFFINITY");
        enabled = (!env || !*env || strcmp(env, "0") != 0) ? 1 : 0;
    }
    return enabled;
}

static inline void dm_android_pin_big_cores(const char *tag) {
    (void)tag;
    prctl(PR_SET_TIMERSLACK, 10000ul, 0, 0, 0);
    setpriority(PRIO_PROCESS, gettid(), -8);
    if (!dm_cpu_affinity_enabled()) return;
    pthread_once(&dm_cpu_topo_once, dm_cpu_topo_discover);
    if (!dm_cpu_topo.heterogeneous) return;
    const cpu_set_t *target = atomic_load_explicit(&dm_cpu_thermal_moderate, memory_order_relaxed)
        ? &dm_cpu_topo.big_cool_set : &dm_cpu_topo.big_set;
    sched_setaffinity(0, sizeof(*target), target);
}

static inline void dm_android_pin_little_cores(const char *tag) {
    (void)tag;
    setpriority(PRIO_PROCESS, gettid(), 10);
    if (!dm_cpu_affinity_enabled()) return;
    pthread_once(&dm_cpu_topo_once, dm_cpu_topo_discover);
    if (!dm_cpu_topo.heterogeneous || !dm_cpu_topo.little_mask) return;
    sched_setaffinity(0, sizeof(dm_cpu_topo.little_set), &dm_cpu_topo.little_set);
}

static inline void dm_android_set_thermal_moderate(int moderate) {
    atomic_store_explicit(&dm_cpu_thermal_moderate, moderate ? 1 : 0, memory_order_relaxed);
}
#else
static inline void dm_android_pin_big_cores(const char *tag) { (void)tag; }
static inline void dm_android_pin_little_cores(const char *tag) { (void)tag; }
static inline void dm_android_set_thermal_moderate(int moderate) { (void)moderate; }
#endif
