import { lazy, Suspense } from 'react'
import { createBrowserRouter, Navigate } from 'react-router-dom'
import { RequireAuth } from '../auth/RequireAuth'
import { RequireRole } from '../auth/RequireRole'
import { RequireAnyPermission, RequirePermission } from '../auth/RequirePermission'
import { useAuth } from '../auth/AuthProvider'
import type { FeaturePermission } from '../auth/permissions'
import { AppShell, EXAM_SETTINGS_PERMISSIONS } from '../layout/AppShell'
import { LoginPage } from '../pages/LoginPage'
import { NotFoundPage } from '../pages/NotFoundPage'
import { ForbiddenPage } from '../pages/ForbiddenPage'
import { PageLoading } from '../components/ui/PageState'
import { RouteErrorBoundary } from './RouteErrorBoundary'

const ClassroomsPage = lazy(() => import('../pages/ClassroomsPage').then((module) => ({ default: module.ClassroomsPage })))
const PcsPage = lazy(() => import('../pages/PcsPage').then((module) => ({ default: module.PcsPage })))
const CommandsPage = lazy(() => import('../pages/CommandsPage').then((module) => ({ default: module.CommandsPage })))
const TokensPage = lazy(() => import('../pages/TokensPage').then((module) => ({ default: module.TokensPage })))
const BrokenPcsPage = lazy(() => import('../pages/BrokenPcsPage').then((module) => ({ default: module.BrokenPcsPage })))
const NetworkPage = lazy(() => import('../pages/NetworkPage').then((module) => ({ default: module.NetworkPage })))
const ReportsPage = lazy(() => import('../pages/ReportsPage').then((module) => ({ default: module.ReportsPage })))
const FilesPage = lazy(() => import('../pages/FilesPage').then((module) => ({ default: module.FilesPage })))
const ScriptLibraryPage = lazy(() => import('../pages/ScriptLibraryPage').then((module) => ({ default: module.ScriptLibraryPage })))
const UsersPage = lazy(() => import('../pages/UsersPage').then((module) => ({ default: module.UsersPage })))
const ClassroomSettingsPage = lazy(() => import('../pages/ClassroomSettingsPage').then((module) => ({ default: module.ClassroomSettingsPage })))
const HelpDeskPage = lazy(() => import('../pages/HelpDeskPage').then((module) => ({ default: module.HelpDeskPage })))
const HelpPage = lazy(() => import('../pages/HelpPage').then((module) => ({ default: module.HelpPage })))
const TeacherPanelPage = lazy(() => import('../pages/TeacherPanelPage').then((module) => ({ default: module.TeacherPanelPage })))
const ExamSettingsPage = lazy(() => import('../pages/ExamSettingsPage').then((module) => ({ default: module.ExamSettingsPage })))
const SystemSettingsPage = lazy(() => import('../pages/SystemSettingsPage').then((module) => ({ default: module.SystemSettingsPage })))

const screen = (element: React.ReactNode) => <Suspense fallback={<section className="content-section"><PageLoading /></section>}>{element}</Suspense>
const adminScreen = (element: React.ReactNode) => <RequireRole roles={['ADMIN']}>{screen(element)}</RequireRole>
const permissionScreen = (permission: FeaturePermission, element: React.ReactNode) => <RequirePermission permission={permission}>{screen(element)}</RequirePermission>

function HomeRedirect() {
  const { hasPermission } = useAuth()
  const first = [
    ['CLASSROOM_VIEW', '/classrooms'], ['PC_VIEW', '/pcs'], ['COMMAND_VIEW', '/commands'],
    ['SCRIPT_LIBRARY_VIEW', '/script-library'], ['TOKEN_VIEW', '/tokens'], ['BROKEN_PC_VIEW', '/broken'],
    ['NETWORK_VIEW', '/network'], ['REPORT_VIEW', '/reports'], ['FILE_DISTRIBUTION_VIEW', '/files'],
    ['CLASSROOM_SETTINGS_VIEW', '/settings/classrooms'], ['SYSTEM_SETTINGS_VIEW', '/settings/system'],
    ['AI_POLICY_EDIT', '/settings/exam'], ['AI_ACTIVITY_VIEW', '/settings/exam'], ['AI_LOCK_RELEASE', '/settings/exam'],
  ] as const
  const destination = first.find(([permission]) => hasPermission(permission))?.[1] || '/forbidden'
  return <Navigate to={destination} replace />
}

export const router = createBrowserRouter([
  { path: '/login', element: <LoginPage />, errorElement: <RouteErrorBoundary /> },
  { path: '/teacher', element: screen(<TeacherPanelPage />), errorElement: <RouteErrorBoundary /> },
  { path: '/help', element: screen(<HelpPage />), errorElement: <RouteErrorBoundary /> },
  {
    element: <RequireAuth />,
    errorElement: <RouteErrorBoundary />,
    children: [{
      element: <AppShell />,
      children: [
        { index: true, element: <HomeRedirect /> },
        { path: '/classrooms', element: permissionScreen('CLASSROOM_VIEW', <ClassroomsPage />) },
        { path: '/classrooms/:groupId', element: permissionScreen('CLASSROOM_VIEW', <ClassroomsPage />) },
        { path: '/pcs', element: permissionScreen('PC_VIEW', <PcsPage />) },
        { path: '/pc', element: <Navigate to="/pcs" replace /> },
        { path: '/pc/monitor', element: <Navigate to="/pcs" replace /> },
        { path: '/commands', element: permissionScreen('COMMAND_VIEW', <CommandsPage />) },
        { path: '/pc/commands', element: <Navigate to="/commands" replace /> },
        { path: '/tokens', element: permissionScreen('TOKEN_VIEW', <TokensPage />) },
        { path: '/pc/tokens', element: <Navigate to="/tokens" replace /> },
        { path: '/broken', element: permissionScreen('BROKEN_PC_VIEW', <BrokenPcsPage />) },
        { path: '/pc/broken', element: <Navigate to="/broken" replace /> },
        { path: '/help-desk', element: permissionScreen('BROKEN_PC_VIEW', <HelpDeskPage />) },
        { path: '/network', element: permissionScreen('NETWORK_VIEW', <NetworkPage />) },
        { path: '/network/:groupId', element: permissionScreen('NETWORK_VIEW', <NetworkPage />) },
        { path: '/reports', element: permissionScreen('REPORT_VIEW', <ReportsPage />) },
        { path: '/files', element: permissionScreen('FILE_DISTRIBUTION_VIEW', <FilesPage />) },
        { path: '/script-library', element: permissionScreen('SCRIPT_LIBRARY_VIEW', <ScriptLibraryPage />) },
        { path: '/settings', element: <Navigate to="/settings/classrooms" replace /> },
        { path: '/settings/classrooms', element: permissionScreen('CLASSROOM_SETTINGS_VIEW', <ClassroomSettingsPage />) },
        { path: '/settings/ip-ranges', element: <Navigate to="/settings/classrooms?tab=ranges" replace /> },
        { path: '/settings/teacher-pcs', element: <Navigate to="/settings/classrooms?tab=teachers" replace /> },
        { path: '/settings/exam', element: <RequireAnyPermission permissions={EXAM_SETTINGS_PERMISSIONS}>{screen(<ExamSettingsPage />)}</RequireAnyPermission> },
        { path: '/ai-activity', element: <Navigate to="/settings/exam?tab=events" replace /> },
        { path: '/settings/users', element: adminScreen(<UsersPage />) },
        { path: '/settings/system', element: permissionScreen('SYSTEM_SETTINGS_VIEW', <SystemSettingsPage />) },
        { path: '/forbidden', element: <ForbiddenPage /> },
      ],
    }],
  },
  { path: '*', element: <NotFoundPage />, errorElement: <RouteErrorBoundary /> },
])
