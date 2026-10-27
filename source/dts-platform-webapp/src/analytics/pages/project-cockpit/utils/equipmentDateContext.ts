import { createContext } from "react";

/** Database calendar day shared by an equipment board and its detail portal. */
export const EquipmentDateContext = createContext<number | undefined>(undefined);
