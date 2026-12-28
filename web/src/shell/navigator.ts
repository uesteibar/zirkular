import { useEffect } from 'react'
import { useNavigate } from 'react-router'

/** `replace`: the page left behind is gone, so Back does not return to it. */
type Options = { replace?: boolean; state?: unknown }
type Navigator = (to: string, options?: Options) => void

let current: Navigator = () => {}

/** Lets code outside a component (a menu's pick handler) change the route. */
export const setNavigator = (fn: Navigator) => {
  current = fn
}
export const goTo = (to: string, options?: Options) => (options ? current(to, options) : current(to))

/** Mounted once inside the router: hands it the router's navigate. */
export function NavigatorBridge() {
  const navigate = useNavigate()
  useEffect(() => {
    setNavigator((to, options) => void navigate(to, options))
  }, [navigate])
  return null
}
