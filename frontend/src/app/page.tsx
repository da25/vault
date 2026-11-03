import { Suspense } from "react";
import { MovieBrowser } from "@/components/MovieBrowser";
import { Skeleton } from "@/components/ui/skeleton";

function GridSkeleton() {
  return (
    <div className="grid grid-cols-2 sm:grid-cols-3 md:grid-cols-4 lg:grid-cols-6 gap-4 p-6">
      {Array.from({ length: 18 }).map((_, i) => (
        <Skeleton key={i} className="aspect-[2/3] rounded-md bg-zinc-800" />
      ))}
    </div>
  );
}

export default function Page() {
  return (
    <Suspense fallback={<GridSkeleton />}>
      <MovieBrowser />
    </Suspense>
  );
}
