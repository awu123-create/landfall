import { fireEvent, render, waitFor } from "@testing-library/vue";
import { describe, expect, it } from "vitest";
import { defineComponent, ref } from "vue";
import {
  Avatar,
  AvatarFallback,
  AvatarImage,
  Badge,
  Button,
  Card,
  CardContent,
  CardDescription,
  CardFooter,
  CardHeader,
  CardTitle,
  Dialog,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
  DialogTrigger,
  Input,
  Label,
  Skeleton,
  Textarea,
  badgeVariants,
  buttonVariants,
  cn,
} from "../index";

describe("@landfall/ui primitives", () => {
  it("merges conflicting Tailwind classes cleanly via cn() and exposes variant helpers", () => {
    expect(cn("px-2 py-1", "px-4")).toBe("py-1 px-4");
    expect(buttonVariants({ variant: "destructive", size: "sm" })).toContain("bg-destructive");
    expect(badgeVariants({ variant: "outline" })).toContain("border-border");
  });

  it("renders accessible Button, Badge, Avatar, Card, and form controls", async () => {
    const FormHarness = defineComponent({
      components: {
        Avatar,
        AvatarFallback,
        AvatarImage,
        Badge,
        Button,
        Card,
        CardContent,
        CardDescription,
        CardFooter,
        CardHeader,
        CardTitle,
        Input,
        Label,
        Skeleton,
        Textarea,
      },
      setup() {
        const title = ref("");
        const body = ref("");
        return { title, body };
      },
      template: `
        <Card>
          <CardHeader>
            <CardTitle>测试卡片</CardTitle>
            <CardDescription>原语渲染契约</CardDescription>
          </CardHeader>
          <CardContent>
            <Avatar>
              <AvatarImage src="/api/v1/public/avatar.png" alt="作者头像" />
              <AvatarFallback>屿</AvatarFallback>
            </Avatar>
            <Badge variant="secondary">纯文本</Badge>
            <Label for="post-title">标题</Label>
            <Input id="post-title" v-model="title" />
            <Label for="post-body">正文</Label>
            <Textarea id="post-body" v-model="body" />
            <Skeleton aria-label="加载骨架" />
          </CardContent>
          <CardFooter>
            <Button type="button" disabled>提交</Button>
          </CardFooter>
        </Card>
      `,
    });

    const { getByLabelText, getByRole, getByText } = render(FormHarness);

    expect(getByText("测试卡片")).toBeTruthy();
    expect(getByText("屿")).toBeTruthy();
    expect(getByText("纯文本")).toBeTruthy();
    expect(getByRole("button", { name: "提交" }).hasAttribute("disabled")).toBe(true);

    const titleInput = getByLabelText("标题") as HTMLInputElement;
    const bodyInput = getByLabelText("正文") as HTMLTextAreaElement;
    await fireEvent.update(titleInput, "海风日记");
    await fireEvent.update(bodyInput, "记录第一条内容");

    expect(titleInput.value).toBe("海风日记");
    expect(bodyInput.value).toBe("记录第一条内容");
  });

  it("opens Dialog with merged custom class and closes via accessible Chinese close button", async () => {
    const DialogHarness = defineComponent({
      components: {
        Button,
        Dialog,
        DialogContent,
        DialogDescription,
        DialogFooter,
        DialogHeader,
        DialogTitle,
        DialogTrigger,
      },
      template: `
        <Dialog>
          <DialogTrigger as-child>
            <Button type="button">打开登录框</Button>
          </DialogTrigger>
          <DialogContent class="max-w-sm">
            <DialogHeader>
              <DialogTitle>登录见屿</DialogTitle>
              <DialogDescription>输入账号密码继续</DialogDescription>
            </DialogHeader>
            <DialogFooter>
              <Button type="button">确认</Button>
            </DialogFooter>
          </DialogContent>
        </Dialog>
      `,
    });

    const { getByRole, findByRole, queryByRole } = render(DialogHarness);

    await fireEvent.click(getByRole("button", { name: "打开登录框" }));
    const dialog = await findByRole("dialog");
    expect(dialog.textContent).toContain("登录见屿");
    // 确认 props.class 经 cn() 覆盖默认 max-w-lg，不被透传拼接重复
    const classTokens = dialog.className.split(/\s+/);
    expect(classTokens).toContain("max-w-sm");
    expect(classTokens).not.toContain("max-w-lg");
    expect(classTokens.filter((token) => token === "max-w-sm")).toHaveLength(1);

    const closeButton = getByRole("button", { name: "关闭弹窗" });
    await fireEvent.click(closeButton);
    await waitFor(() => {
      expect(queryByRole("dialog")).toBeNull();
    });
  });
});
