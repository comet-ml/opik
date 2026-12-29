import { useQuery } from "@tanstack/react-query";
import api from "@/api/api";

type AlertRun = { id: string; name: string; cost: number };

type AlertRunsListResponse = { content: AlertRun[] };

const useAlertRunsList = ({ alertId }: { alertId: string }) =>
  useQuery({
    queryKey: ["alert-runs", { alertId }],
    queryFn: async ({ signal }) => {
      const { data } = await api.get<AlertRunsListResponse>(
        `/v1/private/alerts/${alertId}/runs`,
        {
          signal,
        },
      );
      return data;
    },
  });

export default useAlertRunsList;
