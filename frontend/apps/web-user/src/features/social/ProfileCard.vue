<script setup lang="ts">
import type { UserProfileResp } from "@landfall/shared";
import { Avatar, AvatarFallback, AvatarImage, Badge, Card, CardContent } from "@landfall/ui";
import FollowButton from "./FollowButton.vue";

const props = defineProps<{ profile: UserProfileResp }>();
const emit = defineEmits<{ openFollowers: []; openFollowing: [] }>();
</script>

<template>
  <Card>
    <CardContent class="p-6">
      <div class="flex items-start gap-4">
        <Avatar class="size-20 shrink-0">
          <AvatarImage
            v-if="profile.avatarUrl"
            :src="profile.avatarUrl"
            :alt="`${profile.nickname}的头像`"
          />
          <AvatarFallback class="text-2xl">
            {{ profile.nickname.slice(0, 1).toUpperCase() }}
          </AvatarFallback>
        </Avatar>

        <div class="min-w-0 flex-1 space-y-1">
          <div class="flex items-center gap-2">
            <h1 class="truncate text-xl font-semibold text-foreground">{{ profile.nickname }}</h1>
            <Badge v-if="profile.mutualFollow" variant="secondary">好友</Badge>
          </div>
          <p class="text-sm text-muted-foreground">
            {{ profile.bio || "这个人很神秘，还没有填写简介。" }}
          </p>
          <div class="flex gap-5 pt-2 text-sm">
            <button
              type="button"
              class="text-muted-foreground hover:text-foreground"
              :aria-label="`查看 ${profile.nickname} 的关注列表`"
              @click="emit('openFollowing')"
            >
              <span class="font-semibold text-foreground">{{ profile.followingCount }}</span>
              关注
            </button>
            <button
              type="button"
              class="text-muted-foreground hover:text-foreground"
              :aria-label="`查看 ${profile.nickname} 的粉丝列表`"
              @click="emit('openFollowers')"
            >
              <span class="font-semibold text-foreground">{{ profile.followerCount }}</span>
              粉丝
            </button>
          </div>
        </div>

        <FollowButton
          :user-id="profile.userId"
          :is-following="profile.following"
          :is-mutual-follow="profile.mutualFollow"
          :is-self="profile.self"
        />
      </div>
    </CardContent>
  </Card>
</template>
