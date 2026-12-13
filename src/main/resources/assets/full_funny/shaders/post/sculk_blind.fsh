#version 330

uniform sampler2D InSampler;

in vec2 texCoord;

layout(std140) uniform SculkFade {
    float Fade;
};

out vec4 fragColor;

void main() {
    vec4 inTexel = texture(InSampler, texCoord);

    // 只做去色：Fade = 1 → 纯灰度；Fade = 0 → 原色。
    //
    // 「近处可见、远处黑」的球形雾<b>不在这里做</b> —— 那由原版失明机制实现：
    // SculkDiscEffects 给原版 BLINDNESS ⇒ BlindnessFogEnvironment 把雾距写进
    // FogData UBO ⇒ 所有方块 / 实体着色器按「到相机的距离」混合黑雾。
    // 后处理拿不到可靠的深度（Iris 下恒为最远），屏幕空间渐变又不是球形，
    // 所以这里只负责饱和度，绝不碰亮度 / 距离。
    float luma = dot(inTexel.rgb, vec3(0.299, 0.587, 0.114));
    vec3 col = mix(inTexel.rgb, vec3(luma), Fade);

    fragColor = vec4(col, 1.0);
}
