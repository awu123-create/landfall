package com.landfall.module.media;

/** 媒体域绑定代码实现的固定产品规则（不随部署环境配置变化）。 */
public final class MediaLimits {

    /** 单篇作品图片数量上限。 */
    public static final int MAX_IMAGES_PER_POST = 9;

    /** 单个视频时长上限（秒）。 */
    public static final int MAX_VIDEO_DURATION_SECONDS = 60;

    private MediaLimits() {}
}
