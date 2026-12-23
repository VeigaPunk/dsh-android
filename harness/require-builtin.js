"use strict";
// Android has no prebuilt of this addon. The app starts Node with --expose-internals, which gives the same access.
const requireBuiltin = (id) => require(id);
const isAllowedInternalId = () => true;
const getBindingInfo = () => ({ backend: "expose-internals" });
module.exports = { requireBuiltin, isAllowedInternalId, getBindingInfo, default: { requireBuiltin, isAllowedInternalId, getBindingInfo } };
Object.defineProperty(module.exports, "__esModule", { value: true });
