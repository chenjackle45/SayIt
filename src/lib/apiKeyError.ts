import i18n from "../i18n";

export class ApiKeyReadError extends Error {
  constructor(public code: string) {
    super(i18n.global.t("errors.keychainReadFailed"));
    this.name = "ApiKeyReadError";
  }
}
