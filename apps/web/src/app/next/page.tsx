import type { Metadata } from "next";
import { VaultApp } from "@/features/next/VaultApp";

export const metadata: Metadata = {
  title: "Vault",
  description: "Vault",
};

export default function NextPage() {
  return <VaultApp />;
}
