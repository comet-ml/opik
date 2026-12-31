import { usePermissions } from "@/contexts/PermissionsContext";
import NoAccessPageGuard from "@/v2/layout/NoAccessPageGuard/NoAccessPageGuard";

const OnlineEvaluationPageGuard = () => {
  const {
    permissions: { canViewOnlineEvaluationRules },
  } = usePermissions();

  return (
    <NoAccessPageGuard
      canViewPage={canViewOnlineEvaluationRules}
      message="You don't have permissions to view online evaluation in this workspace."
    />
  );
};

export default OnlineEvaluationPageGuard;
