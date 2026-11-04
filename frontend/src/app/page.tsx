"use client";

import { useState } from "react";
import { ConnectPage } from "@/components/ConnectPage";
import { TrailerBrowser } from "@/components/TrailerBrowser";
import { useQuery } from "@tanstack/react-query";
import { getRDStatus } from "@/lib/api";

export default function Page() {
  const [forceConnected, setForceConnected] = useState(false);

  const { data: status, isLoading } = useQuery({
    queryKey: ["rd-status"],
    queryFn: getRDStatus,
    retry: false,
  });

  const connected = forceConnected || status?.connected;

  if (isLoading) return <div className="min-h-screen bg-[#0a0a0a]" />;
  if (!connected) return <ConnectPage onConnected={() => setForceConnected(true)} />;
  return <TrailerBrowser />;
}
