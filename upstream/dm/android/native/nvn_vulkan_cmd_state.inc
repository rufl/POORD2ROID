// Vulkan 命令状态在每个 command buffer 开始时清空；相同状态无需反复发送驱动命令。
// Clear Vulkan command state at each command-buffer begin; identical state needs no repeated driver commands.
typedef struct graphics_command_state {
    VkPipeline pipeline;
    VkPipelineLayout layout;
    VkDescriptorSet sets[2];
    uint32_t dynamic_offsets[256];unsigned dynamic_count;
    VkViewport viewport;
    VkRect2D scissor;
    float blend[4],bias_units,bias_factor;
    uint32_t stencil_compare[2],stencil_write[2],stencil_reference[2];
    VkBuffer vertices[16],index;
    VkDeviceSize offsets[16],index_offset;
    VkIndexType index_type;
    // Extended dynamic state caches (VK_EXT_extended_dynamic_state{,2} + vertex_input_dynamic_state).
    VkCullModeFlags cull_mode;
    VkFrontFace front_face;
    VkPrimitiveTopology prim_topology;
    VkBool32 depth_test, depth_write, stencil_test, depth_bias_enable;
    VkCompareOp depth_compare;
    ds_st stencil_ops;
    uint32_t vinput_nbind, vinput_nattr;
    VkVertexInputBindingDescription2EXT vinput_binds[16];
    VkVertexInputAttributeDescription2EXT vinput_attrs[16];
    uint32_t valid;
    uint32_t ext_valid;
} graphics_command_state;
static graphics_command_state graphics_commands;
static uint64_t graphics_command_emitted,graphics_command_reused;
static void graphics_command_reset(void) {memset(&graphics_commands,0,sizeof graphics_commands);}
static void graphics_command_apply_ext(VkPrimitiveTopology prim, const poly_st *poly, const ds_st *ds,
    const VkVertexInputBindingDescription2EXT *vbinds, uint32_t nvbinds,
    const VkVertexInputAttributeDescription2EXT *vattrs, uint32_t nvattrs) {
    graphics_command_state *last = &graphics_commands;
    if (gpu_ext.extended_dynamic_state) {
        VkCullModeFlags cull = poly->cull;
        VkFrontFace front = poly->front ? VK_FRONT_FACE_COUNTER_CLOCKWISE : VK_FRONT_FACE_CLOCKWISE;
        VkBool32 dt = ds->dt ? VK_TRUE : VK_FALSE;
        VkBool32 dw = ds->dw ? VK_TRUE : VK_FALSE;
        VkCompareOp df = ds->df ? (VkCompareOp)(ds->df - 1) : VK_COMPARE_OP_ALWAYS;
        VkBool32 st = ds->st ? VK_TRUE : VK_FALSE;
        if (!(last->ext_valid & 1u) || last->cull_mode != cull) {
            gpu_ext.cmd_set_cull_mode(command, cull); last->cull_mode = cull; graphics_command_emitted++;
        } else graphics_command_reused++;
        if (!(last->ext_valid & 2u) || last->front_face != front) {
            gpu_ext.cmd_set_front_face(command, front); last->front_face = front; graphics_command_emitted++;
        } else graphics_command_reused++;
        if (!(last->ext_valid & 4u) || last->prim_topology != prim) {
            gpu_ext.cmd_set_primitive_topology(command, prim); last->prim_topology = prim; graphics_command_emitted++;
        } else graphics_command_reused++;
        if (!(last->ext_valid & 8u) || last->depth_test != dt) {
            gpu_ext.cmd_set_depth_test_enable(command, dt); last->depth_test = dt; graphics_command_emitted++;
        } else graphics_command_reused++;
        if (!(last->ext_valid & 16u) || last->depth_write != dw) {
            gpu_ext.cmd_set_depth_write_enable(command, dw); last->depth_write = dw; graphics_command_emitted++;
        } else graphics_command_reused++;
        if (!(last->ext_valid & 32u) || last->depth_compare != df) {
            gpu_ext.cmd_set_depth_compare_op(command, df); last->depth_compare = df; graphics_command_emitted++;
        } else graphics_command_reused++;
        if (!(last->ext_valid & 64u) || last->stencil_test != st) {
            gpu_ext.cmd_set_stencil_test_enable(command, st); last->stencil_test = st; graphics_command_emitted++;
        } else graphics_command_reused++;
        if (!(last->ext_valid & 128u) ||
            last->stencil_ops.fail_f != ds->fail_f || last->stencil_ops.zpass_f != ds->zpass_f ||
            last->stencil_ops.zfail_f != ds->zfail_f || last->stencil_ops.sf_f != ds->sf_f) {
            gpu_ext.cmd_set_stencil_op(command, VK_STENCIL_FACE_FRONT_BIT,
                ds->fail_f ? (VkStencilOp)(ds->fail_f - 1) : VK_STENCIL_OP_KEEP,
                ds->zpass_f ? (VkStencilOp)(ds->zpass_f - 1) : VK_STENCIL_OP_KEEP,
                ds->zfail_f ? (VkStencilOp)(ds->zfail_f - 1) : VK_STENCIL_OP_KEEP,
                ds->sf_f ? (VkCompareOp)(ds->sf_f - 1) : VK_COMPARE_OP_ALWAYS);
            last->stencil_ops.fail_f = ds->fail_f; last->stencil_ops.zpass_f = ds->zpass_f;
            last->stencil_ops.zfail_f = ds->zfail_f; last->stencil_ops.sf_f = ds->sf_f;
            graphics_command_emitted++;
        } else graphics_command_reused++;
        if (!(last->ext_valid & 256u) ||
            last->stencil_ops.fail_b != ds->fail_b || last->stencil_ops.zpass_b != ds->zpass_b ||
            last->stencil_ops.zfail_b != ds->zfail_b || last->stencil_ops.sf_b != ds->sf_b) {
            gpu_ext.cmd_set_stencil_op(command, VK_STENCIL_FACE_BACK_BIT,
                ds->fail_b ? (VkStencilOp)(ds->fail_b - 1) : VK_STENCIL_OP_KEEP,
                ds->zpass_b ? (VkStencilOp)(ds->zpass_b - 1) : VK_STENCIL_OP_KEEP,
                ds->zfail_b ? (VkStencilOp)(ds->zfail_b - 1) : VK_STENCIL_OP_KEEP,
                ds->sf_b ? (VkCompareOp)(ds->sf_b - 1) : VK_COMPARE_OP_ALWAYS);
            last->stencil_ops.fail_b = ds->fail_b; last->stencil_ops.zpass_b = ds->zpass_b;
            last->stencil_ops.zfail_b = ds->zfail_b; last->stencil_ops.sf_b = ds->sf_b;
            graphics_command_emitted++;
        } else graphics_command_reused++;
        last->ext_valid |= 511u;
    }
    if (gpu_ext.extended_dynamic_state2) {
        VkBool32 db = poly->offset_en ? VK_TRUE : VK_FALSE;
        if (!(last->ext_valid & 512u) || last->depth_bias_enable != db) {
            gpu_ext.cmd_set_depth_bias_enable(command, db); last->depth_bias_enable = db; graphics_command_emitted++;
        } else graphics_command_reused++;
        last->ext_valid |= 512u;
    }
    if (gpu_ext.vertex_input_dynamic_state) {
        int changed = !(last->ext_valid & 1024u) || last->vinput_nbind != nvbinds || last->vinput_nattr != nvattrs ||
            (nvbinds && memcmp(last->vinput_binds, vbinds, nvbinds * sizeof *vbinds)) ||
            (nvattrs && memcmp(last->vinput_attrs, vattrs, nvattrs * sizeof *vattrs));
        if (changed) {
            gpu_ext.cmd_set_vertex_input(command, nvbinds, vbinds, nvattrs, vattrs);
            last->vinput_nbind = nvbinds; last->vinput_nattr = nvattrs;
            if (nvbinds) memcpy(last->vinput_binds, vbinds, nvbinds * sizeof *vbinds);
            if (nvattrs) memcpy(last->vinput_attrs, vattrs, nvattrs * sizeof *vattrs);
            graphics_command_emitted++;
        } else graphics_command_reused++;
        last->ext_valid |= 1024u;
    }
}
static void graphics_command_apply(VkPipeline pipeline,VkPipelineLayout layout,const VkDescriptorSet sets[2],
    const uint32_t *dynamic_offsets,unsigned dynamic_count,
    const VkViewport *viewport,const VkRect2D *scissor,const float blend[4],float units,float factor,const VkStencilOpState faces[2]) {
    graphics_command_state *last=&graphics_commands;
    if(last->pipeline!=pipeline){vkCmdBindPipeline(command,VK_PIPELINE_BIND_POINT_GRAPHICS,pipeline);last->pipeline=pipeline;graphics_command_emitted++;}else graphics_command_reused++;
    // 动态偏移同属绑定状态：只比集合不看偏移，复用的就是上一次的位置。
    // Dynamic offsets are part of the binding state: comparing sets alone would reuse the previous positions.
    if(last->layout!=layout||memcmp(last->sets,sets,sizeof last->sets)||last->dynamic_count!=dynamic_count||memcmp(last->dynamic_offsets,dynamic_offsets,dynamic_count*sizeof *dynamic_offsets)){vkCmdBindDescriptorSets(command,VK_PIPELINE_BIND_POINT_GRAPHICS,layout,0,2,sets,dynamic_count,dynamic_offsets);last->layout=layout;memcpy(last->sets,sets,sizeof last->sets);last->dynamic_count=dynamic_count;memcpy(last->dynamic_offsets,dynamic_offsets,dynamic_count*sizeof *dynamic_offsets);graphics_command_emitted++;}else graphics_command_reused++;
    if(!(last->valid&1)||memcmp(&last->viewport,viewport,sizeof *viewport)){vkCmdSetViewport(command,0,1,viewport);last->viewport=*viewport;graphics_command_emitted++;}else graphics_command_reused++;
    if(!(last->valid&2)||memcmp(&last->scissor,scissor,sizeof *scissor)){vkCmdSetScissor(command,0,1,scissor);last->scissor=*scissor;graphics_command_emitted++;}else graphics_command_reused++;
    if(!(last->valid&4)||memcmp(last->blend,blend,sizeof last->blend)){vkCmdSetBlendConstants(command,blend);memcpy(last->blend,blend,sizeof last->blend);graphics_command_emitted++;}else graphics_command_reused++;
    if(!(last->valid&8)||last->bias_units!=units||last->bias_factor!=factor){vkCmdSetDepthBias(command,units,0,factor);last->bias_units=units;last->bias_factor=factor;graphics_command_emitted++;}else graphics_command_reused++;
    for(unsigned face=0;face<2;face++){
        VkStencilFaceFlags mask=face?VK_STENCIL_FACE_BACK_BIT:VK_STENCIL_FACE_FRONT_BIT;
        uint32_t compare_bit=16u<<face,write_bit=64u<<face,reference_bit=256u<<face;
        if(!(last->valid&compare_bit)||last->stencil_compare[face]!=faces[face].compareMask){vkCmdSetStencilCompareMask(command,mask,faces[face].compareMask);last->stencil_compare[face]=faces[face].compareMask;graphics_command_emitted++;}else graphics_command_reused++;
        if(!(last->valid&write_bit)||last->stencil_write[face]!=faces[face].writeMask){vkCmdSetStencilWriteMask(command,mask,faces[face].writeMask);last->stencil_write[face]=faces[face].writeMask;graphics_command_emitted++;}else graphics_command_reused++;
        if(!(last->valid&reference_bit)||last->stencil_reference[face]!=faces[face].reference){vkCmdSetStencilReference(command,mask,faces[face].reference);last->stencil_reference[face]=faces[face].reference;graphics_command_emitted++;}else graphics_command_reused++;
    }
    last->valid=1023;
}
static void graphics_command_vertices(unsigned slot,VkBuffer buffer,VkDeviceSize offset) {
    if(slot>=16)die("Vulkan command vertex slot");graphics_command_state *last=&graphics_commands;
    if(last->vertices[slot]!=buffer||last->offsets[slot]!=offset){vkCmdBindVertexBuffers(command,slot,1,&buffer,&offset);last->vertices[slot]=buffer;last->offsets[slot]=offset;graphics_command_emitted++;}else graphics_command_reused++;
}
static void graphics_command_index(VkBuffer buffer,VkDeviceSize offset,VkIndexType type) {
    graphics_command_state *last=&graphics_commands;
    if(last->index!=buffer||last->index_offset!=offset||last->index_type!=type){vkCmdBindIndexBuffer(command,buffer,offset,type);last->index=buffer;last->index_offset=offset;last->index_type=type;graphics_command_emitted++;}else graphics_command_reused++;
}
