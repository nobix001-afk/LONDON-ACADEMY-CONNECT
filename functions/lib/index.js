"use strict";
Object.defineProperty(exports, "__esModule", { value: true });
exports.setMemberActive = exports.resetMemberPassword = exports.deleteMember = exports.createMember = void 0;
const v2_1 = require("firebase-functions/v2");
const constants_1 = require("./constants");
(0, v2_1.setGlobalOptions)({
    region: constants_1.REGION,
    maxInstances: 20,
});
var memberManagement_1 = require("./memberManagement");
Object.defineProperty(exports, "createMember", { enumerable: true, get: function () { return memberManagement_1.createMember; } });
Object.defineProperty(exports, "deleteMember", { enumerable: true, get: function () { return memberManagement_1.deleteMember; } });
Object.defineProperty(exports, "resetMemberPassword", { enumerable: true, get: function () { return memberManagement_1.resetMemberPassword; } });
Object.defineProperty(exports, "setMemberActive", { enumerable: true, get: function () { return memberManagement_1.setMemberActive; } });
//# sourceMappingURL=index.js.map