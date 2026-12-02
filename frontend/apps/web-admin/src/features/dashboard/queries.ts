import { statOverview } from "@landfall/shared";
import { useQuery } from "@tanstack/vue-query";

export const statKeys = {
  all: ["admin", "stats"] as const,
  overview: () => [...statKeys.all, "overview"] as const,
};

export function useStatOverviewQuery() {
  return useQuery({
    queryKey: statKeys.overview(),
    queryFn: ({ signal }) => statOverview({ signal }),
  });
}
