import { setGlobalOptions } from "firebase-functions/v2";
import { REGION } from "./constants";

setGlobalOptions({
  region: REGION,
  maxInstances: 20,
});

export {
  createMember,
  deleteMember,
  resetMemberPassword,
  setMemberActive,
} from "./memberManagement";
