import { useEffect, useState } from 'react';
import type { Stay } from '../types/stay';

export function useReservation() {
  const [selected, setSelected] = useState<Stay | null>(null);

  useEffect(() => {
    document.body.style.overflow = selected ? 'hidden' : '';
    return () => { document.body.style.overflow = ''; };
  }, [selected]);

  return { selected, open: setSelected, close: () => setSelected(null) };
}
