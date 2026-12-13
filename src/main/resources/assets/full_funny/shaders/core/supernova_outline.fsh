#version 330

// full_funny:supernova_outline —— 剪影（捕获）片元着色器。
//
// 这条着色器不是独立管线：它通过 NeoForge 的 PipelineModifier 顶替原版
// minecraft:pipeline/outline_cull / outline_no_cull 的顶点 + 片元（见
// SupernovaOutlineShaderRegistration#modifyCapturePipeline）。所以它拿到的东西和
// 原版 rendertype_outline 完全一样：
//   Sampler0    = 几何自己的贴图（实体贴图 / 盔甲贴图 / 物品所在的方块图集）；
//   vertexColor = 顶点色 —— 已经被 OutlineBufferSource 强制写成这只生物的标记色。
// 唯一区别是挂在自己的命名空间下：Iris / Oculus 只接管 minecraft: 命名空间里的原版程序，
// 自定义命名的着色器会原样运行 —— 光影包下轮廓也能保持纯分组色 / 全亮度。
// alpha 阈值与 supernova_edge 的「按贴图定形」保持一致（0.1）：两边必须用同一套
// 「哪些像素算可见」的标准，否则剪影和边圈会错位 / 出现毛边。
//
// ColorModulator 在 26.1.2 里由 RenderType#draw 硬编码成 (1,1,1,1)（见
// SupernovaWarhammerOutlineRenderer#writeEdgeParams 的注释），所以：
//   颜色 = ColorModulator.rgb * vertexColor.rgb = 纯标记色；
//   不透明度 = ColorModulator.a = 1（剪影必须是实心 alpha，边圈用它做内部判定）。
#moj_import <minecraft:dynamictransforms.glsl>

uniform sampler2D Sampler0;

in vec4 vertexColor;
in vec2 texCoord0;

out vec4 fragColor;

void main() {
    vec4 color = texture(Sampler0, texCoord0);
    if (color.a < 0.1) {
        discard;
    }
    fragColor = vec4(ColorModulator.rgb * vertexColor.rgb, ColorModulator.a);
}
