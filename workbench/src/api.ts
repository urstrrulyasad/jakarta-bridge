export interface Session {
  role: 'reader' | 'operator';
  csrf: string;
  jvmAvailable: boolean;
}

export interface Report {
  command: 'scan' | 'manifest';
  inputSha256: string;
  classes?: number;
  changedClasses?: number;
  eligible?: boolean;
  mappings?: string[];
  blockers?: string[];
  linkagePassed: null;
  classification?: 'DECLARED_ONLY_UNVERIFIED';
  dependencies?: string[];
  warnings?: string[];
}

export interface Job {
  id: string;
  name: string;
  status: 'running' | 'complete' | 'failed';
  createdAt: string;
  report?: Report;
  error?: string;
}

export const jobPath = (id:string) => '/jobs/' + encodeURIComponent(id);
export const base = '/api/v1';

export function failure(code?:string) {
  switch(code) {
    case 'jvm-unavailable':
    case 'jvm_unavailable': return 'The Java CLI is unavailable. Check the local Java installation and CLI build.';
    case 'busy':
    case 'queue_full': return 'The workbench is busy. Try again after the current job finishes.';
    case 'too_large':
    case 'file_too_large': return 'This file exceeds the inspection size limit.';
    case 'timeout': return 'The inspection timed out. Try a smaller file.';
    default: return 'The inspection could not finish. Check the input and the local workbench service.';
  }
}

export async function api<T>(path:string, options:RequestInit = {}, expired?:()=>void):Promise<T> {
  const response = await fetch(base + path, { ...options, cache:'no-store', redirect:'error', credentials:'same-origin' });
  if (response.status===401) expired?.();
  if (!response.ok) {
    const {error} = await response.json().catch(()=>({error:''}));
    throw new Error(response.status===403 ? 'Access denied. Check your role or sign in again.'
      : response.status===429 ? 'Too many requests. Wait a moment before trying again.'
      : response.status===413 ? failure('too_large') : failure(error));
  }
  return response.status===204 ? undefined as T : response.json();
}
