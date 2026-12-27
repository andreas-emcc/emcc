/**
 * The user as `GET /api/config` names them, and as web parts see them (`ctx.user`); shared by the main page and
 * a window page, so the window page's bundle need not hold the main page's code.
 */
import type { User } from '@emc2/plugin-sdk';
import type { LoginInfo } from './ui/store.ts';

/** `GET /api/config`'s `user`. */
export type ConfigUser = (NonNullable<LoginInfo['user']> & { readonly permissions?: readonly string[]; readonly noLogin?: boolean }) | null;

/** The user as web parts see it (`ctx.user`): in the no-login mode, the local user has every permission. */
export function webUser(info: ConfigUser): User {
  const permissions: ReadonlySet<string> = new Set(info?.permissions ?? []);
  const noLogin = info?.noLogin ?? false;
  return Object.freeze({
    id: info?.id ?? '',
    name: info?.name ?? '',
    permissions,
    noLogin,
    has: (permission: string) => noLogin || permissions.has(permission),
  });
}
