import { useQuery } from "@tanstack/react-query";
import api from "@/api/api";

type Member = { id: string; name: string; cost: number; share: number };

type MembersListResponse = { content: Member[] };

const useMembersList = ({ search }: { search: string }) =>
  useQuery({
    queryKey: ["members", { search }],
    queryFn: async ({ signal }) => {
      const { data } = await api.get<MembersListResponse>(
        "/v1/private/members",
        {
          signal,
          params: { name: search },
        },
      );
      return data;
    },
  });

export default useMembersList;
