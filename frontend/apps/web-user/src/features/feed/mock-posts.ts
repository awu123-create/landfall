/**
 * 离线演示数据（仅在 `VITE_USE_MOCK_FEED=true` 时启用）。
 *
 * 默认关闭，真实数据由 `GET /api/v1/public/posts`、`/posts/{postId}`、`/posts/search`、`/posts/mine` 提供。
 * 开启离线演示时页面左下角显示「演示数据」角标，封面使用内联 SVG。
 */

import type {
  MyPostItem,
  PostCardItem,
  PostContentType,
  PostDetailItem,
  PostMediaItem,
  PostSortKey,
} from "./models";
import type { PostSearchCriteria } from "./search-criteria";

const TITLES = [
  "在厦门住到了会呼吸的海景民宿",
  "第一次拍星空，失败了 37 次",
  "周末做的三件事：晒被子、磨咖啡、写明信片",
  "旧书店的下午，翻到一本 1987 年的诗集",
  "自制柠檬挞：酥皮翻车但内馅救回来了",
  "城市边缘的野海滩，没有人",
  "徒步 12 公里的碎碎念",
  "胶片洗出来才发现全废了",
  "阳台改造计划 day 3：终于把架子钉上墙",
  "凌晨四点的便利店，只有我和店员",
];

const NICKNAMES = ["阿屿", "Momo", "南山", "小满", "林间", "Juno", "一只鹿", "海盐"];

const TAGS = ["旅行", "日常", "摄影", "美食", "手工", "阅读", "露营", "胶片"];

/**
 * 演示用的标签 ID：保持 UUID 形态，这样从 URL 的 `tagIds` 解析时不会被
 * {@link parseSearchCriteria} 的合法性校验丢弃，点标签能真正触发筛选。
 */
export function mockTagId(index: number): string {
  return `00000000-0000-4000-8000-${String(index).padStart(12, "0")}`;
}

const EXCERPTS = [
  "它翻身的时候我以为它要醒了，结果只是换了个姿势继续睡。",
  "最近在练习一件事：把一天里最难的那件事挪到早上第一个做。",
  "翻到扉页有人用铅笔写了一行字，日期是 1987 年 3 月。",
];

/** 演示作品的正文：与标题对应，保留多段落以便验证详情页的行宽与段落间距。 */
const BODIES = [
  "房间在七楼，推开窗就是海。下午三点退潮，礁石露出来，有人拎着小桶去捡贝壳。\n\n住了三晚，每天都被浪声叫醒。临走前把阳台的椅子转向海，想着下次还来。",
  "第一次拍星空，试了 37 次才对上焦。手冻得按不准快门，三脚架还差点被风吹倒。\n\n最后那张不算完美，但能看见银河从山脊后面爬上来，值了。",
  "晒被子、磨咖啡、写明信片。三件很小的事，做完一下午就过去了。\n\n被子收进来的时候有太阳的味道，这大概是周末最实在的收获。",
  "旧书店在巷子最里面，老板在打瞌睡。翻到一本 1987 年的诗集，扉页有铅笔字。\n\n付钱的时候他抬头说：这本放了很久了，你拿去吧。",
  "酥皮两次都没起层，黄油化得太快。内馅倒是意外的成功，酸甜刚好。\n\n装盘的时候撒了点糖粉，照片看起来比实际好吃。",
  "从市区坐公交到终点站，再走二十分钟。海滩上没有别人，只有一条搁浅的渔船。\n\n风很大，待了半小时就走了。",
  "十二公里，走了四个半小时。前半程一直在爬坡，后半程膝盖开始抗议。\n\n山顶的风把汗吹干的时候，觉得下次还可以再来。",
  "拍了一整卷，冲出来才发现忘记开镜头盖。36 张，全是黑的。\n\n数码的好处这下体会到了。",
  "架子钉歪了一次，拆下来重弄，墙上多了两个洞。\n\n傍晚把花盆搬上去，第一次觉得这个阳台有点用处。",
  "凌晨四点，便利店里只有我和店员。他在补货，我在找一杯热的东西。\n\n结账的时候他说：这个点还醒着？我说加班。他笑了笑，没再问。",
];

function contentTypeAt(index: number): PostContentType {
  if (index % 5 === 3) return "VIDEO";
  if (index % 7 === 6) return "TEXT";
  return "IMAGE";
}

/** 循环取数组元素；索引越界时回退到默认值，避免非空断言。 */
function pick<T>(list: readonly T[], index: number, fallback: T): T {
  return list[index % list.length] ?? fallback;
}

/**
 * 离线占位封面。
 *
 * <p>此前用 picsum.photos 的公网图片，断网演示时会变成空白块（#54）。改为内联 SVG
 * 的 data URI：不依赖网络、不产生额外请求，颜色按序号稳定变化，仍能分辨不同卡片。
 */
function placeholderCover(index: number): string {
  const hue = (index * 47) % 360;
  const svg =
    `<svg xmlns="http://www.w3.org/2000/svg" width="720" height="900" viewBox="0 0 720 900">` +
    `<defs><linearGradient id="g" x1="0" y1="0" x2="1" y2="1">` +
    `<stop offset="0" stop-color="hsl(${hue} 62% 80%)"/>` +
    `<stop offset="1" stop-color="hsl(${(hue + 42) % 360} 52% 60%)"/>` +
    `</linearGradient></defs>` +
    `<rect width="720" height="900" fill="url(#g)"/>` +
    `<circle cx="${180 + (index % 3) * 90}" cy="${420 + (index % 4) * 60}" r="96"` +
    ` fill="hsl(${hue} 60% 96%)" opacity="0.35"/>` +
    `</svg>`;
  return `data:image/svg+xml;utf8,${encodeURIComponent(svg)}`;
}

function buildCard(index: number): PostCardItem {
  const contentType = contentTypeAt(index);
  return {
    postId: `mock-post-${index + 1}`,
    title: pick(TITLES, index, "未命名作品"),
    contentType,
    coverUrl: contentType === "TEXT" ? null : placeholderCover(index),
    coverAspect:
      contentType === "VIDEO" ? "9:16" : index % 3 === 0 ? "1:1" : index % 3 === 1 ? "3:4" : "4:5",
    excerpt: contentType === "TEXT" ? EXCERPTS[index % EXCERPTS.length] : undefined,
    author: {
      userId: `mock-user-${(index % NICKNAMES.length) + 1}`,
      nickname: pick(NICKNAMES, index, "匿名用户"),
      avatarUrl: null,
    },
    tags: [{ tagId: mockTagId(index % TAGS.length), name: pick(TAGS, index, "日常") }],
    stats: {
      likeCount: 380 + index * 264,
      collectCount: 12 + index,
      commentCount: 3 + (index % 9),
      ratingCount: 12 + index * 2,
      ratingAvg: 4.2 + (index % 8) / 10,
    },
    createdAt: new Date(Date.UTC(2026, 10, 26 - index, 2, 30)).toISOString(),
  };
}

/** 首页发现流的临时数据。 */
export async function fetchDiscoverFeed(sort: PostSortKey = "LATEST"): Promise<PostCardItem[]> {
  const all = Array.from({ length: 10 }, (_, index) => buildCard(index));
  // 演示数据同样按档位排序，方便验证 UI 切换是否生效。
  switch (sort) {
    case "HOT":
      return [...all].sort((a, b) => b.stats.likeCount - a.stats.likeCount);
    case "TOP_RATED":
      return [...all].sort((a, b) => b.stats.ratingAvg - a.stats.ratingAvg);
    case "RECOMMEND":
    case "LATEST":
    default:
      return [...all].sort((a, b) => (a.createdAt < b.createdAt ? 1 : -1));
  }
}

function buildDetail(postId: string): PostDetailItem | null {
  const index = Number(postId.replace("mock-post-", "")) - 1;
  if (!Number.isInteger(index) || index < 0) return null;

  const card = buildCard(index);
  return {
    ...card,
    content: pick(BODIES, index, "记录一下今天。"),
    media: buildMockMedia(card, index),
    rating: { avg: card.stats.ratingAvg, count: card.stats.ratingCount },
    currentUser: null,
  };
}

/** 图文作品给 2~5 张占位图以验证轮播；视频作品给 1 条 RANGE 播放项。 */
function buildMockMedia(card: PostCardItem, index: number): PostMediaItem[] {
  if (card.contentType === "TEXT") {
    return [];
  }
  if (card.contentType === "VIDEO") {
    return [
      {
        assetId: `asset-${index}-v`,
        mediaType: "VIDEO",
        rawUrl: card.coverUrl ?? "",
        coverUrl: card.coverUrl,
        playMode: "RANGE",
        width: 1080,
        height: 1920,
      },
    ];
  }
  const count = 2 + (index % 4);
  return Array.from({ length: count }, (_, offset) => {
    const cover = placeholderCover(index * 10 + offset);
    return {
      assetId: `asset-${index}-${offset}`,
      mediaType: "IMAGE" as const,
      rawUrl: cover,
      coverUrl: cover,
      playMode: "IMAGE" as const,
      width: 1080,
      height: 1440,
    };
  });
}

/** 详情页的临时数据；不存在的 ID 返回 null，用于验证 404 分支。 */
export async function fetchPostDetail(postId: string): Promise<PostDetailItem | null> {
  return buildDetail(postId);
}

/**
 * 检索的临时实现，镜像后端语义：关键词大小写不敏感、日期左闭右开、内容形态精确匹配。
 *
 * <p>TODO(#25)：后端检索接口已合入 dev，接真接口时把 `queries.ts` 里的依赖换成生成的
 * `search` 请求函数即可，筛选表单与结果网格不需要改动。
 */
export async function fetchSearch(criteria: PostSearchCriteria): Promise<PostCardItem[]> {
  const keyword = criteria.keyword?.trim().toLowerCase();
  const all = Array.from({ length: 10 }, (_, index) => buildCard(index));

  return all.filter((post) => {
    if (keyword) {
      const haystack = `${post.title} ${post.excerpt ?? ""}`.toLowerCase();
      if (!haystack.includes(keyword)) return false;
    }
    if (criteria.contentType && post.contentType !== criteria.contentType) return false;
    const day = post.createdAt.slice(0, 10);
    if (criteria.from && day < criteria.from) return false;
    if (criteria.to && day > criteria.to) return false;
    if (criteria.tagIds?.length) {
      const ids = new Set(post.tags?.map((tag) => tag.tagId) ?? []);
      if (!criteria.tagIds.every((tagId) => ids.has(tagId))) return false;
    }
    return true;
  });
}

const MY_VISIBILITY = ["PUBLIC", "PUBLIC", "PRIVATE", "FRIENDS", "PUBLIC", "FRIENDS"] as const;
const MY_STATUS = [
  "PUBLISHED",
  "PUBLISHED",
  "PUBLISHED",
  "PUBLISHED",
  "TAKEDOWN",
  "PUBLISHED",
] as const;

/**
 * 演示用的公开热门标签：从演示作品里聚合出现次数，保证与搜索的 tagIds 过滤口径一致。
 */
export async function fetchHotTags(
  limit: number,
): Promise<{ tagId: string; name: string; postCount: number }[]> {
  const posts = Array.from({ length: 10 }, (_, index) => buildCard(index));
  const counts = new Map<string, { tagId: string; name: string; postCount: number }>();

  posts.forEach((post) => {
    post.tags?.forEach((tag) => {
      const existing = counts.get(tag.tagId);
      if (existing) {
        existing.postCount += 1;
      } else {
        counts.set(tag.tagId, { tagId: tag.tagId, name: tag.name, postCount: 1 });
      }
    });
  });

  return [...counts.values()]
    .sort((a, b) => b.postCount - a.postCount || a.name.localeCompare(b.name, "zh-Hans-CN"))
    .slice(0, limit);
}

/** 「我的作品」的临时数据：包含私密、仅好友与被下架的作品，用来验证状态展示。 */
export async function fetchMyPosts(): Promise<MyPostItem[]> {
  return Array.from({ length: 6 }, (_, index) => ({
    ...buildCard(index),
    visibility: MY_VISIBILITY[index % MY_VISIBILITY.length] ?? "PUBLIC",
    status: MY_STATUS[index % MY_STATUS.length] ?? "PUBLISHED",
  }));
}
