import { setGlobalOptions } from "firebase-functions/v2";
import { REGION } from "./constants";

setGlobalOptions({
  region: REGION,
  maxInstances: 20,
});

export {
  completeFirstLoginPasswordChange,
  createMember,
  deleteMember,
  ensureOwnerAccount,
  provisionEmployeeLoginAccount,
  provisionStudentLoginAccount,
  resetMemberPassword,
  setMemberActive,
  updateMemberPermissions,
} from "./memberManagement";
