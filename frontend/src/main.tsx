import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter } from 'react-router'
import '@fontsource-variable/instrument-sans'
import '@fontsource-variable/manrope'
import './styles.css'
import './suppliers/suppliers.css'
import { App } from './App'

createRoot(document.getElementById('root')!).render(<StrictMode><BrowserRouter><App /></BrowserRouter></StrictMode>)
