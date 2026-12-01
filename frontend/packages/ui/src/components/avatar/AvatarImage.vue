<script setup lang="ts">
import type { HTMLAttributes } from "vue";
import { AvatarImage, type AvatarImageProps } from "reka-ui";
import { cn } from "../../lib/utils";

const props = defineProps<AvatarImageProps & { class?: HTMLAttributes["class"] }>();
</script>

<template>
  <AvatarImage
    :src="props.src"
    :referrer-policy="props.referrerPolicy"
    :cross-origin="props.crossOrigin"
    :as="props.as"
    :as-child="props.asChild"
    :class="cn('aspect-square size-full object-cover', props.class)"
  />
</template>
