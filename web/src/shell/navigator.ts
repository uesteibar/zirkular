import { useEffect } from 'react'
import { useNavigate } from 'react-router'

type Navigator = (to: string) => void

let current: Navigator = () => {}

/** Lets code outside a component (a menu's pick handler) change the route. */
export const setNavigator = (fn: Navigator) => {
  current = fn
}
export const goTo = (to: string) => current(to)

/** Mounted once inside the router: hands it the router's navigate. */
export function NavigatorBridge() {
  const navigate = useNavigate()
  useEffect(() => {
    setNavigator((to) => void navigate(to))
  }, [navigate])
  return null
}
