#version 330

// full_funny:supernova_outline —— 剪影（捕获）顶点着色器。
// 26.1.2 的约定：矩阵不再是独立 uniform，而是 std140 UBO，用 #moj_import 引入；
//   minecraft:dynamictransforms.glsl → ModelViewMat / ColorModulator / ModelOffset / TextureMat
//   minecraft:projection.glsl      → ProjMat
// 顶点属性名必须和 RenderPipeline 里声明的顶点格式（POSITION_TEX_COLOR）一致：
// ~ Position / Color / UV0。
#moj_import <minecraft:dynamictransforms.glsl>
#moj_import <minecraft:projection.glsl>

in vec3 Position;
in vec4 Color;
in vec2 UV0;

out vec4 vertexColor;
out vec2 texCoord0;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);

    vertexColor = Color;
    texCoord0 = UV0;
}
