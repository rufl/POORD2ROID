// 完成后的批次复用映射 uniform 页；未完成的绘制始终保留各自的数据版本。
// Reuse mapped uniform pages only after a batch completes; pending draws keep their own data versions.
enum { UNIFORM_CHUNK_SLOTS = 64, UNIFORM_DRIVER_HISTORY = 8, UNIFORM_COMPACT_BYTES = 4u << 20, UNIFORM_COMPACT_TAIL = 65536 };
typedef struct uniform_chunk {
    vk_buffer buffer;
    uint32_t used,dirty[UNIFORM_CHUNK_SLOTS];
    uint64_t byte_used,byte_flushed;
    struct uniform_chunk *next;
} uniform_chunk;
typedef struct uniform_driver_entry {
    VkDescriptorBufferInfo info;
    uint8_t data[0x968];
    uint32_t size;
    uint64_t hash;
} uniform_driver_entry;
typedef struct uniform_driver_cache {
    VkDescriptorBufferInfo info;
    uint8_t data[0x968];
    uint32_t size,state_valid;
    uint64_t hash;
    uniform_driver_entry history[UNIFORM_DRIVER_HISTORY];
    unsigned history_count,history_cursor;
} uniform_driver_cache;
static uniform_chunk *uniform_chunks,*uniform_current;
static uint64_t uniform_stride,uniform_align,uniform_arena_bytes,uniform_driver_hits;
static uniform_driver_cache uniform_drivers[6][2];
static uint64_t uniform_driver_fast_hits,uniform_driver_builds,uniform_driver_avoided_bytes,uniform_clear_avoided_bytes;
static int uniform_compact_enabled(void) {
#ifdef DM_VK_REFERENCE_GATES
    return 0;
#else
    static int value = -1;
    if (UNLIKELY(value < 0)) {
        const char *env = getenv("DM_VK_COMPACT_UBO_ARENA");
        value = env && *env ? (strcmp(env, "0") != 0) : (perf_config_int("compact_ubo_arena", 1) != 0);
        LOG("[vulkan-ubo] compact_ubo_arena=%d", value);
    }
    return value;
#endif
}
static uint64_t uniform_hash_bytes(const void *data, size_t size) {
#if defined(__ARM_FEATURE_CRC32)
    const uint8_t *p = data;
    uint32_t c1 = 0xffffffffu, c2 = 0x9e3779b9u;
    size_t i = 0;
    for (; i + 8 <= size; i += 8) { uint64_t w; memcpy(&w, p + i, 8); c1 = __builtin_arm_crc32cd(c1, w); c2 = __builtin_arm_crc32d(c2, w); }
    for (; i < size; i++) { c1 = __builtin_arm_crc32cb(c1, p[i]); c2 = __builtin_arm_crc32b(c2, p[i]); }
    return ((uint64_t)c1 << 32) | c2;
#else
    const uint8_t *bytes = data;
    const uint64_t m = 0xc6a4a7935bd1e995ull;
    uint64_t h = 14695981039346656037ull ^ ((uint64_t)size * m);
    while (size >= 8) { uint64_t w; memcpy(&w, bytes, 8); w *= m; w ^= w >> 47; w *= m; h ^= w; h *= m; bytes += 8; size -= 8; }
    if (size) { uint64_t tail = 0; memcpy(&tail, bytes, size); h ^= tail; h *= m; }
    h ^= h >> 47; h *= m; h ^= h >> 47;
    return h;
#endif
}
static int uniform_driver_current(unsigned stage,unsigned kind,VkDescriptorBufferInfo *info) {
    uniform_driver_cache *cache=&uniform_drivers[stage][kind];
    if(!cache->state_valid)return 0;
    *info=cache->info;uniform_driver_hits++;uniform_driver_fast_hits++;uniform_driver_avoided_bytes+=cache->size;return 1;
}
static void uniform_flush_dirty_chunks(void) {
    int compact = uniform_compact_enabled();
    for (uniform_chunk *c = uniform_chunks; c; c = c->next) {
        if (c->buffer.coherent || !c->buffer.memory) continue;
        if (compact) {
            if (c->byte_used > c->byte_flushed) {
                buffer_flush_range_queue(c->buffer.memory, c->byte_flushed, c->byte_used - c->byte_flushed, c->buffer.capacity);
                c->byte_flushed = c->byte_used;
            }
        } else {
            if (c->used > c->byte_flushed) {
                uint64_t off = c->byte_flushed * uniform_stride;
                uint64_t len = (c->used - c->byte_flushed) * uniform_stride;
                buffer_flush_range_queue(c->buffer.memory, off, len, c->buffer.capacity);
                c->byte_flushed = c->used;
            }
        }
    }
}
static void uniform_reset(void) {
    // descriptor_reset 的调用点已等待该批次的 fence，才允许覆盖这些内存。
    // descriptor_reset is called after this batch's fence, before any of its memory is overwritten.
    for(uniform_chunk *c=uniform_chunks;c;c=c->next){c->used=0;c->byte_used=0;c->byte_flushed=0;}
    uniform_current=uniform_chunks;
    for(unsigned stage=0;stage<6;stage++)for(unsigned kind=0;kind<2;kind++){
        uniform_drivers[stage][kind].size=0;uniform_drivers[stage][kind].state_valid=0;
        uniform_drivers[stage][kind].history_count=0;uniform_drivers[stage][kind].history_cursor=0;
    }
}
static uniform_chunk *uniform_chunk_new(void) {
    if(!uniform_stride){
        uint64_t alignment=gpu_limits.minUniformBufferOffsetAlignment;
        if(!alignment)alignment=1;
        uniform_align=alignment<256?256:alignment;
        uniform_stride=(65536+alignment-1)/alignment*alignment;
        if(gpu_limits.maxUniformBufferRange<65536)die("Vulkan uniform range below 64 KiB");
    }
    uniform_chunk *c=calloc(1,sizeof *c);if(!c)die("Vulkan uniform arena allocation");
    uint64_t bytes = uniform_compact_enabled() ? (uint64_t)(UNIFORM_COMPACT_BYTES + UNIFORM_COMPACT_TAIL) : uniform_stride*UNIFORM_CHUNK_SLOTS;
    c->buffer=buffer_create(bytes);
    if(uniform_compact_enabled()){
        // Zero only the 64 KiB guard tail once; active sub-allocations overwrite their prefix and zero their small alignment tail.
        memset((uint8_t*)c->buffer.mapped + UNIFORM_COMPACT_BYTES, 0, UNIFORM_COMPACT_TAIL);
        if(!c->buffer.coherent)buffer_flush_range_queue(c->buffer.memory, UNIFORM_COMPACT_BYTES, UNIFORM_COMPACT_TAIL, c->buffer.capacity);
    }else{
        memset(c->buffer.mapped,0,bytes);
        if(!c->buffer.coherent)buffer_flush_whole(&c->buffer);
    }
    uniform_arena_bytes+=c->buffer.capacity;immutable_buffer_bytes+=c->buffer.capacity;return c;
}
// 调用方必须立即完整覆盖 dirty 字节；仅旧数据尾部需要清零。
// The caller must immediately overwrite all dirty bytes; only the old tail needs clearing.
static VkDescriptorBufferInfo uniform_allocate_mode(uint32_t dirty,uint8_t **data,int overwrite) {
    if(dirty>65536)die("Vulkan uniform write range");
    if(!uniform_current){uniform_chunks=uniform_chunk_new();uniform_current=uniform_chunks;}
    if(uniform_compact_enabled()){
        uint64_t need = dirty ? dirty : uniform_align;
        uint64_t alloc_size = (need + uniform_align - 1) & ~(uniform_align - 1);
        if(alloc_size > 65536) alloc_size = 65536;
        while(uniform_current->byte_used + alloc_size > UNIFORM_COMPACT_BYTES){
            if(!uniform_current->next)uniform_current->next=uniform_chunk_new();
            uniform_current=uniform_current->next;
        }
        uint64_t offset = uniform_current->byte_used;
        uniform_current->byte_used += alloc_size;
        uniform_current->used = 1;
        *data = (uint8_t*)uniform_current->buffer.mapped + offset;
        if(!overwrite){ memset(*data, 0, alloc_size); }
        else if(alloc_size > dirty){ memset(*data + dirty, 0, alloc_size - dirty); }
        return (VkDescriptorBufferInfo){uniform_current->buffer.buffer, offset, alloc_size};
    }
    while(uniform_current->used==UNIFORM_CHUNK_SLOTS){if(!uniform_current->next)uniform_current->next=uniform_chunk_new();uniform_current=uniform_current->next;}
    unsigned slot=uniform_current->used++;uint64_t offset=slot*uniform_stride;
    *data=(uint8_t*)uniform_current->buffer.mapped+offset;
    // 页最初全零；新前缀由调用方完整覆盖，仅清旧前缀多出的尾部，保留全部 64 KiB 零填充语义。
    // Pages start zero; callers replace the new prefix, so clear only the excess old tail and preserve all 64 KiB zero-padding semantics.
    uint32_t old=uniform_current->dirty[slot];
    uint32_t clear_start=overwrite?dirty:0;
    if(overwrite)uniform_clear_avoided_bytes+=old<dirty?old:dirty;
    if(old>clear_start)memset(*data+clear_start,0,old-clear_start);
    uniform_current->dirty[slot]=dirty;
    return (VkDescriptorBufferInfo){uniform_current->buffer.buffer,offset,65536};
}
// 原接口保持全零内容；明确完整覆盖的调用方才可省去前缀清零。
// Preserve the original zero-filled allocation contract; only explicit full-overwrite callers skip prefix clearing.
static VkDescriptorBufferInfo uniform_allocate(uint32_t dirty,uint8_t **data) {
    return uniform_allocate_mode(dirty,data,0);
}
static VkDescriptorBufferInfo uniform_allocate_overwrite(uint32_t dirty,uint8_t **data) {
    return uniform_allocate_mode(dirty,data,1);
}
static VkDescriptorBufferInfo uniform_driver(unsigned stage,unsigned kind,const uint8_t *data,uint32_t size) {
    if(stage>=6||kind>=2||!size||size>sizeof uniform_drivers[0][0].data)die("Vulkan uniform driver range");
    uniform_driver_cache *cache=&uniform_drivers[stage][kind];
    uniform_driver_builds++;cache->state_valid=1;
    uint64_t h=uniform_hash_bytes(data,size);
    if(cache->size==size&&cache->hash==h&&!memcmp(cache->data,data,size)){uniform_driver_hits++;return cache->info;}
    for(unsigned i=0;i<cache->history_count;i++){
        uniform_driver_entry *entry=&cache->history[i];
        if(entry->size==size&&entry->hash==h&&!memcmp(entry->data,data,size)){
            cache->info=entry->info;memcpy(cache->data,data,size);cache->size=size;cache->hash=h;
            uniform_driver_hits++;return entry->info;
        }
    }
    uint8_t *mapped;cache->info=uniform_allocate_overwrite(size,&mapped);memcpy(mapped,data,size);
    memcpy(cache->data,data,size);cache->size=size;cache->hash=h;
    uniform_driver_entry *entry=&cache->history[cache->history_cursor];
    entry->info=cache->info;memcpy(entry->data,data,size);entry->size=size;entry->hash=h;
    cache->history_cursor=(cache->history_cursor+1)%UNIFORM_DRIVER_HISTORY;
    if(cache->history_count<UNIFORM_DRIVER_HISTORY)cache->history_count++;
    return cache->info;
}
