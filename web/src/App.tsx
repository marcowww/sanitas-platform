import type { ReactNode } from 'react'
import { Navigate, NavLink, Route, Routes } from 'react-router'
import { useSession } from './auth/session'
import { SignIn } from './auth/SignIn'
import { Invitations } from './carer/Invitations'
import { OpenShift } from './carer/OpenShift'
import { MyShifts } from './carer/MyShifts'
import { OpenShifts } from './carer/OpenShifts'
import { Profile } from './carer/Profile'
import { NewShift } from './manager/NewShift'
import { RequestList } from './manager/RequestList'
import { ShiftDetail } from './manager/ShiftDetail'
import { ShiftList } from './manager/ShiftList'
import { ShiftSettings } from './manager/ShiftSettings'

export function App() {
  const { persona } = useSession()
  if (!persona) return <SignIn />

  // The key drops everything on screen when someone else signs in.
  return persona.role === 'CARER' ? (
    <Shell key={persona.subject} kind="carer" links={[['/my-shifts', 'My shifts'], ['/invitations', 'Invitations'], ['/open-shifts', 'Open shifts'], ['/profile', 'Profile']]}>
      <Route path="/my-shifts/:show?" element={<MyShifts />} />
      <Route path="/invitations" element={<Invitations />} />
      <Route path="/open-shifts" element={<OpenShifts />} />
      <Route path="/open-shifts/:id" element={<OpenShift />} />
      <Route path="/profile" element={<Profile />} />
      <Route path="*" element={<Navigate to="/my-shifts" replace />} />
    </Shell>
  ) : (
    <Shell key={persona.subject} kind="manager" links={[['/shifts', 'Shifts'], ['/requests', 'Requests'], ['/settings', 'Settings']]}>
      <Route path="/shifts" element={<ShiftList />} />
      <Route path="/shifts/new" element={<NewShift />} />
      <Route path="/shifts/:id" element={<ShiftDetail />} />
      <Route path="/requests" element={<RequestList />} />
      <Route path="/settings" element={<ShiftSettings />} />
      <Route path="*" element={<Navigate to="/shifts" replace />} />
    </Shell>
  )
}

function Shell({ kind, links, children }: { kind: 'carer' | 'manager'; links: [string, string][]; children: ReactNode }) {
  const { persona, signOut } = useSession()
  return (
    <div className={`shell shell-${kind}`}>
      <header className="top">
        <span className="brand">Sanitas</span>
        <nav aria-label="Main">
          {links.map(([to, label]) => <NavLink key={to} to={to}>{label}</NavLink>)}
        </nav>
        <span className="who">
          <span>{persona?.name}</span>
          <button type="button" onClick={signOut}>Switch user</button>
        </span>
      </header>
      <main><Routes>{children}</Routes></main>
    </div>
  )
}
