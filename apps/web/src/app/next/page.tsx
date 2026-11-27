import type { Metadata } from "next";
import { VaultShelf } from "@/features/next/VaultShelf";

export const metadata: Metadata = {
  title: "Vault",
  description: "Vault",
};

export default function NextPage() {
  return <VaultShelf />;
}
