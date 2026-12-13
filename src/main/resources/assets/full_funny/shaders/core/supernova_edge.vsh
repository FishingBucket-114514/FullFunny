#version 330

// full_funny:supernova_edge —— 边圈顶点着色器。
//
// 26.1.2 里这条管线是「全屏三角形」：没有顶点缓冲（VertexFormat.EMPTY）也没有矩阵，
// 顶点坐标全靠 gl_VertexID 造出来 —— 和原版 minecraft:core/screenquad 完全一样的写法。
// 屏幕 UV（0..1，左上角原点，和采样剪影纹理的坐标系一致）直接插值传给片元。
out vec2 screenUV;

void main() {
    vec2 uv = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
    gl_Position = vec4(uv * vec2(2.0, 2.0) + vec2(-1.0, -1.0), 0.0, 1.0);
    screenUV = uv;
}
