import createClient from "openapi-fetch";
import type { paths } from "./schema.d.ts";

/** Single typed client for all backend API calls. baseUrl="" uses Next.js rewrites. */
export const apiClient = createClient<paths>({ baseUrl: "" });
